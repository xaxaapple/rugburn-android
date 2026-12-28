// The DualSense's own voice over Bluetooth: adaptive triggers and HD haptics.
//
// Android gives an app no way to say either, so this small program runs as root and writes to the
// controller's /dev/hidraw node. The game starts it through `su` and talks to it over a pipe; when
// the pipe closes, it lets go of the triggers and leaves.
//
// Report layouts as documented by hid-playstation / dualsensectl (0x31, triggers) and SAxense
// (0x32, haptics: 3000 Hz, stereo, signed 8 bit).
//
// Lines it reads:
//   S speed load rpm boost skid grounded throttle brake      the car, once per picture
//   E kind strength pan                                      something happened
//   Z                                                        hands off: silence, free triggers
//
// Usage: dshelper [gain 0..100] [trigger strength 0..100] [--test]
#include <dirent.h>
#include <fcntl.h>
#include <poll.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <string>
#include <vector>

namespace {

constexpr int RATE = 3000, FRAMES = 32, STATE_BYTES = 78, HAPTIC_BYTES = 142;
constexpr double TICK = double(FRAMES) / RATE;
constexpr float TAU = 6.2831853f;

uint32_t crc32_output(const uint8_t *data, size_t size) {
    uint32_t crc = 0xFFFFFFFFu;
    auto feed = [&](uint8_t byte) {
        crc ^= byte;
        for (int i = 0; i < 8; i++) crc = (crc >> 1) ^ (0xEDB88320u & (0u - (crc & 1)));
    };
    feed(0xA2);  // the Bluetooth header byte of an output report
    for (size_t i = 0; i < size; i++) feed(data[i]);
    return ~crc;
}

void seal(uint8_t *report, size_t size) {
    uint32_t crc = crc32_output(report, size - 4);
    for (int i = 0; i < 4; i++) report[size - 4 + i] = uint8_t(crc >> (8 * i));
}

double now() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec * 1e-9;
}

float clamp01(float x) { return std::isfinite(x) ? std::min(1.0f, std::max(0.0f, x)) : 0.0f; }

// ---------------------------------------------------------------------------------------------
// The controller

/// The /dev/hidraw node of a DualSense or DualSense Edge on Bluetooth.
std::string find_pad(int *seen_nodes) {
    DIR *dir = opendir("/sys/class/hidraw");
    if (!dir) return "";
    std::string found;
    while (dirent *entry = readdir(dir)) {
        if (strncmp(entry->d_name, "hidraw", 6)) continue;
        ++*seen_nodes;
        std::string path = std::string("/sys/class/hidraw/") + entry->d_name + "/device/uevent";
        FILE *f = fopen(path.c_str(), "r");
        if (!f) continue;
        char line[256];
        while (fgets(line, sizeof line, f)) {
            unsigned bus = 0, vendor = 0, product = 0;
            if (sscanf(line, "HID_ID=%x:%x:%x", &bus, &vendor, &product) == 3 && bus == 5 && vendor == 0x054C &&
                (product == 0x0CE6 || product == 0x0DF2))
                found = std::string("/dev/") + entry->d_name;
        }
        fclose(f);
    }
    closedir(dir);
    return found;
}

// ---------------------------------------------------------------------------------------------
// Triggers

struct Trigger {
    uint8_t bytes[11] = {0x05};  // mode and ten parameters; 0x05 is "free"
    bool operator==(const Trigger &o) const { return !memcmp(bytes, o.bytes, sizeof bytes); }
};

/// Resistance (0x21) or vibration (0x26) over the ten zones of the travel, strengths 0..8.
Trigger zones(uint8_t mode, const int (&strength)[10], int hertz = 0) {
    Trigger t;
    uint32_t force = 0;
    uint16_t active = 0;
    for (int i = 0; i < 10; i++) {
        int s = std::min(8, std::max(0, strength[i]));
        if (!s) continue;
        active |= uint16_t(1u << i);
        force |= uint32_t(s - 1) << (3 * i);
    }
    if (!active) return t;
    t.bytes[0] = mode;
    t.bytes[1] = uint8_t(active);
    t.bytes[2] = uint8_t(active >> 8);
    for (int i = 0; i < 4; i++) t.bytes[3 + i] = uint8_t(force >> (8 * i));
    if (mode == 0x26) t.bytes[9] = uint8_t(hertz);
    return t;
}

Trigger from(uint8_t mode, int first, int strength, int hertz = 0, float scale = 1) {
    int s[10] = {};
    int scaled = scale <= 0 ? 0 : std::max(1, int(std::lround(strength * scale)));
    for (int i = first; i < 10; i++) s[i] = scaled;
    return zones(mode, s, hertz);
}

// ---------------------------------------------------------------------------------------------
// Haptics

struct Voice {
    float left, right;  // 0..127
    float from, to;     // Hz, swept over the life of the voice
    float noise;        // 0 = pure tone, 1 = pure noise
    float life, age = 0;
};

struct Car {
    float speed = 0, load = 0, rpm = 0, skid = 0, throttle = 0, brake = 0;
    bool boost = false, grounded = true, live = false;
};

struct Synth {
    std::vector<Voice> voices;
    Car car;
    float engine_phase = 0, boost_phase = 0, low = 0, rough = 0;
    uint32_t seed = 0x1234567;

    float noise() {
        seed ^= seed << 13;
        seed ^= seed >> 17;
        seed ^= seed << 5;
        return float(seed % 2001) / 1000.0f - 1.0f;
    }

    void add(float strength, float pan, float amp, float from, float to, float grain, float life) {
        float a = amp * clamp01(strength);
        pan = std::isfinite(pan) ? std::min(1.0f, std::max(-1.0f, pan)) : 0;
        if (voices.size() > 24) voices.erase(voices.begin());
        voices.push_back({a * std::min(1.0f, 1.0f - pan), a * std::min(1.0f, 1.0f + pan), from, to, grain, life});
    }

    void event(const std::string &kind, float s, float pan) {
        if (kind == "nail") add(s, pan, 55, 210, 160, 0.2f, 0.045f);
        else if (kind == "mortar") add(s, pan, 120, 75, 35, 0.15f, 0.24f);
        else if (kind == "rail") add(s, pan, 100, 320, 70, 0.0f, 0.20f);
        else if (kind == "torch") add(s, pan, 40, 120, 120, 0.9f, 0.10f);
        else if (kind == "saw") add(s, pan, 80, 115, 190, 0.3f, 0.14f);
        else if (kind == "shot") add(s, pan, 75, 130, 80, 0.3f, 0.11f);
        else if (kind == "hit") add(s, pan, 115, 110, 55, 0.45f, 0.14f);
        else if (kind == "ram") add(s, pan, 127, 70, 35, 0.35f, 0.20f);
        else if (kind == "land") add(s, pan, 120, 55, 30, 0.2f, 0.18f);
        else if (kind == "boom") add(s, pan, 127, 48, 28, 0.5f, 0.38f);
        else if (kind == "wreck") {
            add(s, -0.6f, 127, 60, 25, 0.5f, 0.6f);
            add(s, 0.6f, 127, 45, 30, 0.6f, 0.6f);
        } else if (kind == "boost") add(s, pan, 90, 45, 130, 0.35f, 0.25f);
        else if (kind == "tire") add(s, pan, 100, 260, 40, 0.7f, 0.18f);
        else if (kind == "pickup") add(s, pan, 45, 250, 420, 0.0f, 0.08f);
        else if (kind == "lock") add(s, pan, 50, 330, 330, 0.0f, 0.12f);
    }

    /// The next report's worth of samples. False if all of it is silence.
    bool render(float gain, int8_t *out) {
        bool heard = false;
        for (int n = 0; n < FRAMES; n++) {
            float left = 0, right = 0, grain = noise();
            low += (grain - low) * 0.22f;
            if (car.live) {
                if (car.grounded) {
                    // The motor through the chassis: faint standing still, fuller under load.
                    float busy = std::max(car.throttle, car.speed * 0.6f);
                    engine_phase = std::fmod(engine_phase + TAU * (32.0f + car.rpm * 95.0f) / RATE, TAU);
                    float hum = busy > 0.03f ? (3.0f + 9.0f * car.load + 5.0f * car.rpm) * (std::sin(engine_phase) + 0.35f * std::sin(2 * engine_phase)) : 0;
                    // The floor under the wheels.
                    rough += (low - rough) * 0.35f;
                    float floor_ = rough * 16.0f * car.speed;
                    float slide = car.skid > 0.12f ? low * 55.0f * car.skid : 0;
                    left += hum + floor_ + slide;
                    right += hum + floor_ + slide;
                }
                if (car.boost) {
                    boost_phase = std::fmod(boost_phase + TAU * 62.0f / RATE, TAU);
                    float push = 22.0f * std::sin(boost_phase) + 40.0f * low;
                    left += push;
                    right += push;
                }
            }
            for (Voice &v : voices) {
                float t = v.age / v.life;
                if (t >= 1) continue;
                float hertz = v.from + (v.to - v.from) * t;
                float fade = (1 - t) * (1 - t);
                float wave = std::sin(TAU * (v.from * v.age + (hertz - v.from) * v.age * 0.5f));
                float s = (wave * (1 - v.noise) + grain * v.noise) * fade;
                left += v.left * s;
                right += v.right * s;
                v.age += 1.0f / RATE;
            }
            out[2 * n] = int8_t(std::lround(std::max(-127.0f, std::min(127.0f, left * gain))));
            out[2 * n + 1] = int8_t(std::lround(std::max(-127.0f, std::min(127.0f, right * gain))));
            heard |= out[2 * n] || out[2 * n + 1];
        }
        voices.erase(std::remove_if(voices.begin(), voices.end(), [](const Voice &v) { return v.age >= v.life; }),
                     voices.end());
        return heard;
    }
};

// ---------------------------------------------------------------------------------------------

struct Pad {
    int fd = -1;
    uint8_t seq = 0, counter = 0;

    void close_() {
        if (fd >= 0) close(fd);
        fd = -1;
    }

    bool send(const uint8_t *report, size_t size) {
        if (fd < 0) return false;
        ssize_t n = write(fd, report, size);
        if (n == ssize_t(size) || (n < 0 && (errno == EAGAIN || errno == EINTR))) return true;
        printf("lost write failed: %s\n", strerror(errno));
        close_();
        return false;
    }

    bool triggers(const Trigger &right, const Trigger &left) {
        uint8_t r[STATE_BYTES] = {0x31};
        r[1] = uint8_t(seq << 4);
        seq = (seq + 1) & 15;
        r[2] = 0x10;
        // The common block starts at 3. Only the two trigger motors are ours; rumble and lights
        // stay with the system.
        r[3] = 0x04 | 0x08;
        memcpy(r + 3 + 10, right.bytes, sizeof right.bytes);
        memcpy(r + 3 + 21, left.bytes, sizeof left.bytes);
        seal(r, sizeof r);
        return send(r, sizeof r);
    }

    bool haptics(const int8_t *samples) {
        uint8_t r[HAPTIC_BYTES] = {0x32, 0x00, 0x91, 0x07, 0xFE, 0, 0, 0, 0, 0xFF, counter++, 0x92, 0x40};
        memcpy(r + 13, samples, FRAMES * 2);
        seal(r, sizeof r);
        return send(r, sizeof r);
    }
};

struct Feel {
    Trigger right, left;
};

/// What the two triggers should feel like now. `kick` is a shot or a blow that is still shaking.
Feel triggers_for(const Car &car, float kick, float scale) {
    Feel f;
    if (!car.live || scale <= 0) return f;
    if (kick > 0) {
        f.right = f.left = from(0x26, 0, 1 + int(5 * clamp01(kick)), 28, scale);
        return f;
    }
    // Throttle, right: in the air the wheels spin free and so does the trigger.
    if (car.boost) f.right = from(0x26, 1, 5, 38, scale);
    else if (car.grounded && car.skid > 0.45f) f.right = from(0x26, 2, 3, 18, scale);
    else if (car.grounded) f.right = from(0x21, 3, 1 + int(2.5f * clamp01(car.load)), 0, scale);
    // Brake, left: heavier the faster the car is, and it stutters when the tyres let go.
    if (car.grounded && car.brake > 0.3f && car.skid > 0.3f && car.speed > 0.1f) f.left = from(0x26, 3, 5, 14, scale);
    else f.left = from(0x21, 3, 2 + int(4 * clamp01(car.speed)), 0, scale);
    return f;
}

int run(float gain, float scale, bool test) {
    setvbuf(stdout, nullptr, _IOLBF, 0);
    fcntl(STDIN_FILENO, F_SETFL, fcntl(STDIN_FILENO, F_GETFL) | O_NONBLOCK);
    Pad pad;
    Synth synth;
    Feel sent;
    std::string input;
    double next = now(), seek = 0, heard_at = now(), kick_until = 0, refresh = 0, started = now();
    float kick = 0;
    int quiet = 100;
    bool reported = false, end = false;

    while (!end) {
        double t = now();
        if (pad.fd < 0 && t >= seek) {
            seek = t + 1.5;
            int nodes = 0;
            std::string path = find_pad(&nodes);
            if (!path.empty()) {
                pad.fd = open(path.c_str(), O_WRONLY | O_NONBLOCK | O_CLOEXEC);
                if (pad.fd < 0) printf("error open %s: %s\n", path.c_str(), strerror(errno));
                else {
                    printf("ready %s uid %d\n", path.c_str(), int(getuid()));
                    reported = false;
                    sent = Feel{};
                    refresh = 0;
                }
            } else if (!reported) {
                printf("nopad no DualSense on Bluetooth (uid %d, hidraw nodes %d)\n", int(getuid()), nodes);
                reported = true;
            }
            if (test && pad.fd < 0) return 2;
        }

        if (test) {
            // Four seconds of show: a wall on both triggers, then taps left and right, then an engine.
            double at = t - started;
            synth.car = Car{};
            synth.car.live = true;
            synth.car.grounded = at > 2.0;
            synth.car.speed = float(std::max(0.0, (at - 2.0) / 2.0));
            synth.car.rpm = synth.car.load = synth.car.throttle = synth.car.speed;
            synth.car.boost = at > 3.0;
            heard_at = t;
            static int step = 0;
            const char *show[] = {"hit", "hit", "rail", "boom"};
            if (step < 4 && at > 0.2 + 0.45 * step) {
                synth.event(show[step], 1, step == 0 ? -1.0f : step == 1 ? 1.0f : 0);
                step++;
            }
            if (at > 4.5) break;
        }

        // Sleep until the next report is due, listening meanwhile.
        int wait = std::max(0, int((next - now()) * 1000));
        pollfd in{STDIN_FILENO, POLLIN, 0};
        if (!test && poll(&in, 1, wait) > 0) {
            char buffer[2048];
            ssize_t n = read(STDIN_FILENO, buffer, sizeof buffer);
            if (n == 0) end = true;
            if (n > 0) input.append(buffer, size_t(n));
            for (size_t cut; (cut = input.find('\n')) != std::string::npos; input.erase(0, cut + 1)) {
                std::string line = input.substr(0, cut);
                char kind[16] = {};
                float a = 0, b = 0, c = 0, d = 0, e = 0, g = 0, h = 0, i = 0;
                if (sscanf(line.c_str(), "S %f %f %f %f %f %f %f %f", &a, &b, &c, &d, &e, &g, &h, &i) == 8) {
                    synth.car = {clamp01(a), clamp01(b), clamp01(c), clamp01(e), clamp01(h), clamp01(i), d > 0.5f, g > 0.5f, true};
                    heard_at = now();
                } else if (sscanf(line.c_str(), "E %15s %f %f", kind, &a, &b) == 3) {
                    synth.event(kind, a, b);
                    bool shakes = !strcmp(kind, "hit") || !strcmp(kind, "ram") || !strcmp(kind, "boom") ||
                                  !strcmp(kind, "land") || !strcmp(kind, "mortar") || !strcmp(kind, "rail");
                    if (shakes && a > 0.3f) {
                        kick = a;
                        kick_until = now() + 0.09;
                    }
                } else if (line == "Z") {
                    synth.car = Car{};
                    synth.voices.clear();
                    kick_until = 0;
                }
            }
            if (input.size() > 4096) input.clear();
        } else if (test) {
            poll(nullptr, 0, wait);
        }

        t = now();
        if (t < next) continue;
        next += TICK;
        if (t - next > 0.1) next = t + TICK;  // fell behind: do not send a burst
        // A game that hangs or sleeps must not leave the pad buzzing.
        if (t - heard_at > 1.0) synth.car = Car{};

        Feel wanted = triggers_for(synth.car, t < kick_until ? kick : 0, scale);
        if (pad.fd >= 0 && (!(wanted.right == sent.right) || !(wanted.left == sent.left) || (synth.car.live && t > refresh))) {
            if (pad.triggers(wanted.right, wanted.left)) {
                sent = wanted;
                refresh = t + 0.5;
            }
        }
        int8_t samples[FRAMES * 2];
        bool heard = synth.render(gain, samples);
        quiet = heard ? 0 : quiet + 1;
        // A few silent reports to settle, then nothing: the radio has other work.
        if (pad.fd >= 0 && quiet < 5) pad.haptics(samples);
    }

    if (pad.fd >= 0) {
        int8_t silence[FRAMES * 2] = {};
        pad.haptics(silence);
        pad.triggers(Trigger{}, Trigger{});
        pad.close_();
    }
    return 0;
}

}  // namespace

#ifndef DSHELPER_NO_MAIN
int main(int argc, char **argv) {
    float gain = 1, scale = 1;
    bool test = false;
    int numbers = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--test")) test = true;
        else (numbers++ ? scale : gain) = float(atof(argv[i])) / 100.0f;
    }
    return run(std::min(1.5f, std::max(0.0f, gain)), clamp01(scale), test);
}
#endif
