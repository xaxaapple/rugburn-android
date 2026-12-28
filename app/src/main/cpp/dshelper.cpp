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
//   S <18 numbers, then 6 per wheel>          the car, once per picture (see parse_car)
//   E kind strength pan                       something happened
//   Z                                         hands off: silence, free triggers
//
// The feel is built the way Astro's Playroom is remembered for: silent when nothing touches the
// hands, each floor with its own grain under each wheel, blows that come from their side, and a
// trigger that tells what the pedal or the weapon is doing.
//
// Usage: dshelper [gain 0..100] [trigger strength 0..100] [--test]
#include <dirent.h>
#include <fcntl.h>
#include <poll.h>
#include <sys/resource.h>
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
constexpr uint8_t BUFFER = 48;  // what the pad collects before it plays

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
// What the game says about the car

constexpr int WHEELS = 10;

struct Wheel {
    bool contact = false;
    int surface = 0;                        // GroundSurface, in the order of core_sim/src/surface.rs
    float slip = 0, load = 0, travel = 0;   // travel: suspension position over its full travel
    float side = 0;                         // -1 left, 1 right
};

struct Car {
    float speed = 0;  // units/s
    float pace = 0;   // share of top speed
    float forward = 1, throttle = 0, brake = 0, rpm = 0;
    int gear = 1;
    float shift = 0, air = 0, heat = 0, skid = 0, charge = 0, lock = 0;
    bool boost = false, overheated = false, firing = false, live = false;
    int weapon = 0;  // PrimaryWeapon: nails, mortar, rail, torch, saws
    int wheels = 0;
    Wheel wheel[WHEELS];

    bool grounded() const {
        for (int i = 0; i < wheels; i++)
            if (wheel[i].contact) return true;
        return false;
    }
    /// The surface under the first wheel that touches something.
    int floor() const {
        for (int i = 0; i < wheels; i++)
            if (wheel[i].contact) return wheel[i].surface;
        return 0;
    }
};

// ---------------------------------------------------------------------------------------------
// Triggers

struct Trigger {
    uint8_t bytes[11] = {0x05};  // mode and ten parameters; 0x05 is "free"
    bool operator==(const Trigger &o) const { return !memcmp(bytes, o.bytes, sizeof bytes); }
};

/// Resistance (0x21) or vibration (0x26) over the ten zones of the travel, strengths 0..8.
Trigger zones(uint8_t mode, const int (&strength)[10], float scale, int hertz = 0) {
    Trigger t;
    uint32_t force = 0;
    uint16_t active = 0;
    for (int i = 0; i < 10; i++) {
        if (strength[i] <= 0 || scale <= 0) continue;
        int s = std::min(8, std::max(1, int(std::lround(strength[i] * scale))));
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

Trigger shake(int first, int strength, int hertz, float scale) {
    int s[10] = {};
    for (int i = first; i < 10; i++) s[i] = strength;
    return zones(0x26, s, scale, hertz);
}

/// A pedal: nothing for the first `first` zones, then a ramp from `low` to `high`.
Trigger pedal(int first, float low, float high, float scale, int stop = 0) {
    int s[10] = {};
    for (int i = first; i < 10; i++) s[i] = int(std::lround(low + (high - low) * float(i - first) / float(9 - first)));
    s[9] = std::min(8, s[9] + stop);
    return zones(0x21, s, scale);
}

/// A short event the triggers take part in.
struct Kick {
    int strength = 0, hertz = 0;
    double until = 0;
    bool both = false;  // blows reach the throttle too; gunfire stays on the other trigger
};

struct Feel {
    Trigger right, left;
};

Feel triggers_for(const Car &car, const Kick &kick, double t, float scale) {
    Feel f;
    if (!car.live || scale <= 0) return f;
    bool grounded = car.grounded();
    int floor_ = car.floor();

    // Throttle: every floor has its own weight. In the air and between gears it goes loose.
    static const int HEAVY[13] = {2, 5, 4, 2, 3, 3, 2, 2, 1, 3, 6, 1, 8};
    if (!grounded || car.shift > 0) f.right = Trigger{};
    else if (car.boost) f.right = shake(1, 5, 45, scale);
    else if (car.throttle > 0.5f && car.skid > 0.45f) f.right = shake(2, floor_ == 11 ? 2 : 4, floor_ == 11 ? 55 : 24, scale);
    else {
        float weight = float(HEAVY[floor_]) + 2.5f * (1 - std::min(1.0f, car.pace * 2.5f));
        f.right = pedal(2, std::max(1.0f, weight - 1), weight + 1, scale, 2);
    }

    // Brake: a pedal that stiffens with speed, stutters when the tyres let go, ticks in reverse.
    if (car.brake > 0.1f && car.forward < 0 && car.speed > 2) f.left = shake(3, 2, 9, scale);
    else if (grounded && car.brake > 0.25f && car.skid > 0.3f && car.pace > 0.12f) f.left = shake(3, 6, 17, scale);
    else f.left = pedal(2, 1 + 2 * car.pace, 3 + 5 * car.pace, scale);

    // The weapon.
    if (car.firing && car.weapon == 2 && car.charge > 0.02f)
        f.left = shake(0, 1 + int(4 * car.charge), 12 + int(110 * car.charge), scale);
    else if (car.firing && car.weapon == 3) f.left = shake(0, 2, 85, scale);

    if (t < kick.until) {
        f.left = shake(0, kick.strength, kick.hertz, scale);
        if (kick.both) f.right = shake(0, kick.strength, kick.hertz, scale);
    }
    return f;
}

// ---------------------------------------------------------------------------------------------
// Haptics

struct Voice {
    float left, right;  // 0..127
    float from, to;     // Hz, swept over the life of the voice
    float noise;        // 0 = pure tone, 1 = pure noise
    float life;         // seconds
    float wait;         // seconds before it starts
    float age = 0, phase = 0, held = 0;
};

/// The feel of one floor: a grain every `every` units of road, per wheel.
struct Texture {
    float every, loose;  // distance and how irregular it is
    float from, to, noise, life, amp;
};

constexpr Texture FLOORS[13] = {
    {14.0f, 0.05f, 95, 70, 0.10f, 0.018f, 42},    // hardwood: the seams between boards, silence between
    {1.5f, 0.70f, 55, 40, 0.75f, 0.024f, 15},     // carpet: dense, soft
    {3.0f, 0.50f, 45, 35, 0.40f, 0.038f, 18},     // fabric: slow folds
    {9.0f, 0.00f, 190, 150, 0.04f, 0.010f, 55},   // plastic track: hard joints, dead regular
    {5.0f, 0.40f, 80, 60, 0.30f, 0.030f, 32},     // cardboard: hollow knocks
    {1.8f, 0.80f, 280, 220, 0.90f, 0.007f, 17},   // paper: crackle
    {4.0f, 0.30f, 320, 310, 0.00f, 0.045f, 20},   // metal: ringing
    {3.5f, 0.10f, 200, 170, 0.08f, 0.011f, 34},   // hard plastic: bricks
    {7.0f, 0.60f, 430, 420, 0.00f, 0.014f, 16},   // glass: thin ticks
    {2.5f, 0.30f, 65, 55, 0.20f, 0.028f, 24},     // rubber
    {2.2f, 0.50f, 60, 170, 0.30f, 0.032f, 34},    // soda: sticky pops
    {6.0f, 0.60f, 40, 35, 0.55f, 0.055f, 9},      // oil: barely there
    {2.0f, 0.20f, 140, 30, 0.40f, 0.048f, 60},    // glue: peeling off
};

struct Synth {
    std::vector<Voice> voices;
    Car car, last;
    float odometer[WHEELS] = {}, next[WHEELS] = {}, slide_phase[WHEELS] = {};
    float low[2] = {}, putter = 0, boost_phase = 0, charge_phase = 0, beep = 0, tick = 0;
    double updated = 0;
    uint32_t seed = 0x1234567;

    float noise() {
        seed ^= seed << 13;
        seed ^= seed >> 17;
        seed ^= seed << 5;
        return float(seed % 2001) / 1000.0f - 1.0f;
    }

    /// pan -1 is the left hand, 1 the right one.
    void add(float pan, float amp, float from, float to, float grain, float life, float wait = 0) {
        pan = std::isfinite(pan) ? std::min(1.0f, std::max(-1.0f, pan)) : 0;
        if (voices.size() > 64) voices.erase(voices.begin());
        voices.push_back({amp * std::min(1.0f, 1.0f - pan), amp * std::min(1.0f, 1.0f + pan), from, to, grain, life, wait});
    }

    /// A new picture of the car. What changed since the last one is what the hands feel.
    void update(const Car &now_, double t) {
        float dt = float(t - updated);
        bool follows = car.live && dt > 0 && dt < 0.5f;
        updated = t;
        last = car;
        car = now_;
        if (!follows) return;
        for (int i = 0; i < car.wheels; i++) {
            const Wheel &w = car.wheel[i], &o = last.wheel[i];
            float pan = w.side * 0.85f;
            float rate = (w.travel - o.travel) / std::max(dt, 1.0f / 60);
            if (w.contact && !o.contact && last.air > 0.12f) {
                // Each wheel touches down on its own.
                float hard = clamp01(0.4f + last.air);
                add(pan, 100 * hard, 75, 32, 0.25f, 0.10f);
            } else if (w.contact && o.contact && w.surface != o.surface) {
                // The lip of the rug, the edge of a book.
                add(pan, 30 + 45 * car.pace, 85, 45, 0.3f, 0.055f);
            } else if (w.contact && o.contact && rate > 1.6f) {
                add(pan, std::min(105.0f, 28 * rate), 90, 40, 0.15f, 0.05f);
            }
        }
        if (car.gear != last.gear && car.pace > 0.05f) {
            add(0, 60, 130, 60, 0.15f, 0.035f);
            add(0, 45, 70, 50, 0.05f, 0.05f, 0.05f);
        }
        if (car.boost && !last.boost) add(0, 95, 45, 190, 0.45f, 0.32f);
        if (car.overheated && !last.overheated)
            for (int i = 0; i < 4; i++) add(i & 1 ? 0.7f : -0.7f, 70, 220, 90, 0.5f, 0.05f, 0.09f * i);
    }

    void event(const std::string &kind, float s, float pan) {
        float a = clamp01(s);
        if (kind == "nail") {
            add(0, 62 * a, 240, 170, 0.15f, 0.016f);
            add(0, 34 * a, 90, 60, 0.05f, 0.030f);
        } else if (kind == "mortar") {
            add(0, 90 * a, 260, 120, 0.4f, 0.025f);
            add(0, 127 * a, 70, 28, 0.1f, 0.30f);
        } else if (kind == "rail") {
            add(0, 127 * a, 420, 60, 0.05f, 0.14f);
            add(-0.8f, 60 * a, 200, 80, 0.3f, 0.12f, 0.07f);
            add(0.8f, 40 * a, 180, 70, 0.3f, 0.12f, 0.13f);
        } else if (kind == "saw") add(0, 80 * a, 100, 290, 0.2f, 0.16f);
        else if (kind == "shot") add(0, 75 * a, 160, 80, 0.3f, 0.06f);
        else if (kind == "hit") {
            add(pan, 110 * a, 150, 70, 0.45f, 0.07f);
            add(pan, 70 * a, 60, 40, 0.1f, 0.14f);
        } else if (kind == "ram") {
            add(pan, 127 * a, 85, 30, 0.3f, 0.22f);
            add(pan, 80 * a, 330, 130, 0.75f, 0.06f);
        } else if (kind == "land") add(0, 90 * a, 50, 28, 0.15f, 0.16f);
        else if (kind == "boom") {
            add(pan, 127 * a, 60, 22, 0.35f, 0.45f);
            for (int i = 0; i < 9; i++) add(pan + noise() * 0.6f, (55 - 4 * i) * a, 190, 90, 0.8f, 0.018f, 0.12f + 0.045f * i);
        } else if (kind == "wreck") {
            add(0, 127, 65, 20, 0.45f, 0.75f);
            for (int i = 0; i < 14; i++) add(noise(), 100.0f - 6 * i, 260, 60, 0.6f, 0.035f, 0.05f * i);
        } else if (kind == "tire") {
            add(pan, 127, 350, 40, 0.8f, 0.09f);
            add(pan, 70, 90, 30, 0.9f, 0.35f, 0.08f);
        } else if (kind == "pickup") {
            const float note[3] = {190, 250, 330};
            for (int i = 0; i < 3; i++) add(-0.6f + 0.6f * i, 55, note[i], note[i], 0, 0.06f, 0.055f * i);
        } else if (kind == "lock") {
            add(-1, 70, 340, 340, 0, 0.07f);
            add(1, 70, 340, 340, 0, 0.07f, 0.11f);
        } else if (kind == "tick") add(0, 75, 180, 160, 0.05f, 0.05f);
        else if (kind == "go") {
            add(0, 100, 90, 260, 0.1f, 0.22f);
            add(0, 80, 260, 260, 0, 0.10f, 0.20f);
        } else if (kind == "crush") {
            add(0, 127, 50, 20, 0.5f, 0.55f);
            add(0, 90, 200, 50, 0.8f, 0.20f, 0.1f);
        } else if (kind == "break")
            for (int i = 0; i < 6; i++) add(pan, 70 * a, 300 - 30 * i, 120, 0.55f, 0.014f, 0.022f * i);
        else if (kind == "emp") {
            add(-1, 100 * a, 400, 50, 0.2f, 0.35f);
            add(1, 100 * a, 50, 400, 0.2f, 0.35f);
        } else if (kind == "ignite")
            for (int i = 0; i < 12; i++) add(noise(), 40, 240, 100, 0.9f, 0.012f, 0.03f * i);
    }

    /// The next report's worth of samples. False if all of it is silence.
    bool render(float gain, int8_t *out) {
        bool heard = false;
        const float dt = 1.0f / RATE;
        for (int n = 0; n < FRAMES; n++) {
            float side_out[2] = {0, 0};
            float grain = noise();
            low[0] += (grain - low[0]) * 0.18f;
            low[1] += (noise() - low[1]) * 0.18f;
            if (car.live) {
                for (int i = 0; i < car.wheels; i++) {
                    const Wheel &w = car.wheel[i];
                    if (!w.contact) continue;
                    int hand = w.side > 0 ? 1 : 0;
                    const Texture &floor_ = FLOORS[w.surface];
                    if (car.speed > 1.5f) {
                        odometer[i] += car.speed * dt;
                        if (odometer[i] >= next[i]) {
                            odometer[i] = 0;
                            next[i] = floor_.every * (1 + floor_.loose * noise());
                            float strength = floor_.amp * (0.45f + 0.55f * car.pace) * (0.5f + 0.5f * std::min(1.5f, w.load));
                            add(w.side * 0.85f, strength, floor_.from, floor_.to, floor_.noise, floor_.life);
                        }
                    }
                    // Sliding: a squeal that stutters on hard floors, a dull drag on soft ones.
                    if (w.slip > 0.25f && car.speed > 3) {
                        float much = clamp01((w.slip - 0.25f) * 1.6f);
                        bool soft = w.surface == 1 || w.surface == 2;
                        slide_phase[i] = std::fmod(slide_phase[i] + TAU * (210.0f + 60.0f * low[hand]) * dt, TAU);
                        float s = soft ? low[hand] * 60 : std::sin(slide_phase[i]) * (0.55f + low[hand]) * 26;
                        side_out[hand] += s * much * 0.6f;
                    }
                }
                // Pulling away: the motor's strokes, gone once the car rolls.
                if (car.grounded() && car.throttle > 0.4f && car.pace < 0.3f) {
                    float before = putter;
                    putter = std::fmod(putter + (16.0f + 45.0f * car.rpm) * dt, 1.0f);
                    if (putter < before) add(0, 34 * car.throttle * (1 - car.pace / 0.3f), 75, 50, 0.1f, 0.022f);
                }
                if (car.boost) {
                    boost_phase = std::fmod(boost_phase + TAU * 68.0f * dt, TAU);
                    float push = 13 * std::sin(boost_phase) + 26 * low[0];
                    side_out[0] += push;
                    side_out[1] += push;
                }
                if (car.firing && car.weapon == 3) {  // the torch hisses
                    side_out[0] += (grain - low[0]) * 16 + low[0] * 22;
                    side_out[1] += (grain - low[1]) * 16 + low[1] * 22;
                } else if (car.firing && car.charge > 0.02f && (car.weapon == 2 || (car.weapon == 0 && car.charge < 0.95f))) {
                    // The rail winding up, the gatling spinning up.
                    charge_phase = std::fmod(charge_phase + TAU * (45.0f + 260.0f * car.charge) * dt, TAU);
                    float s = std::sin(charge_phase) * (8 + 46 * car.charge * car.charge);
                    side_out[0] += s;
                    side_out[1] += s;
                }
                if (car.lock > 0.02f) {  // the seeker closing in: beeps that crowd together
                    beep += dt * (3 + 14 * car.lock);
                    if (beep >= 1) {
                        beep = 0;
                        add(0, 45, 330, 330, 0, 0.03f);
                    }
                }
                if (car.heat > 0.75f && !car.overheated && car.firing) {  // nearly too hot: the metal ticks
                    tick += dt * (2 + 22 * (car.heat - 0.75f));
                    if (tick >= 1) {
                        tick = 0;
                        add(noise(), 42, 380, 300, 0.2f, 0.008f);
                    }
                }
            }
            for (Voice &v : voices) {
                if (v.wait > 0) {
                    v.wait -= dt;
                    continue;
                }
                float t = v.age / v.life;
                if (t >= 1) continue;
                v.phase = std::fmod(v.phase + TAU * (v.from + (v.to - v.from) * t) * dt, TAU);
                v.held += (grain - v.held) * 0.45f;
                // Fast attack, then a steep fall: a knock, not a buzz.
                float env = std::min(1.0f, v.age / 0.0015f) * (1 - t) * (1 - t) * (1 - t * 0.3f);
                float s = (std::sin(v.phase) * (1 - v.noise) + v.held * v.noise * 1.4f) * env;
                side_out[0] += v.left * s;
                side_out[1] += v.right * s;
                v.age += dt;
            }
            for (int c = 0; c < 2; c++) {
                out[2 * n + c] = int8_t(std::lround(std::max(-127.0f, std::min(127.0f, side_out[c] * gain))));
                heard |= out[2 * n + c] != 0;
            }
        }
        voices.erase(std::remove_if(voices.begin(), voices.end(), [](const Voice &v) { return v.wait <= 0 && v.age >= v.life; }),
                     voices.end());
        return heard;
    }

    void quiet() {
        car = Car{};
        voices.clear();
    }
};

/// What an event does to the triggers.
void kick_for(const char *kind, float s, double t, Kick &kick) {
    struct Row {
        const char *kind;
        int strength, hertz;
        float seconds;
        bool both;
    };
    static const Row rows[] = {
        {"nail", 4, 24, 0.07f, false},  {"mortar", 8, 36, 0.11f, true}, {"rail", 8, 130, 0.13f, false},
        {"saw", 5, 60, 0.10f, false},   {"shot", 5, 30, 0.07f, false},  {"hit", 4, 32, 0.07f, false},
        {"ram", 8, 28, 0.12f, true},    {"boom", 7, 18, 0.18f, true},   {"wreck", 8, 12, 0.45f, true},
        {"crush", 8, 10, 0.40f, true},  {"land", 6, 22, 0.08f, true},   {"tire", 8, 14, 0.20f, true},
        {"emp", 7, 150, 0.30f, true},
    };
    for (const Row &row : rows) {
        if (strcmp(kind, row.kind) || s < 0.25f) continue;
        int strength = std::max(1, int(std::lround(row.strength * clamp01(s))));
        // A light tap does not cut short a heavy blow.
        if (t < kick.until && strength < kick.strength) return;
        kick = {strength, row.hertz, t + row.seconds, row.both};
    }
}

/// "S" and then numbers: the car, then five for each wheel.
bool parse_car(const char *text, Car &car) {
    char *end = nullptr;
    auto number = [&](float &out) {
        out = strtof(text, &end);
        bool ok = end != text && std::isfinite(out);
        text = end;
        return ok;
    };
    float v[18];
    for (float &x : v)
        if (!number(x)) return false;
    car = Car{};
    car.speed = std::fabs(v[0]);
    car.pace = clamp01(v[1]);
    car.forward = v[2] < 0 ? -1.0f : 1.0f;
    car.throttle = clamp01(v[3]);
    car.brake = clamp01(v[4]);
    car.rpm = clamp01(v[5]);
    car.gear = int(v[6]);
    car.shift = v[7];
    car.boost = v[8] > 0.5f;
    car.air = v[9];
    car.heat = clamp01(v[10]);
    car.overheated = v[11] > 0.5f;
    car.skid = clamp01(v[12]);
    car.firing = v[13] > 0.5f;
    car.charge = clamp01(v[14]);
    car.weapon = int(v[15]);
    car.lock = clamp01(v[16]);
    car.wheels = std::min(WHEELS, std::max(0, int(v[17])));
    for (int i = 0; i < car.wheels; i++) {
        float w[6];
        for (float &x : w)
            if (!number(x)) return false;
        car.wheel[i] = {w[0] > 0.5f, std::min(12, std::max(0, int(w[1]))), clamp01(w[2]), std::max(0.0f, w[3]), w[4], w[5]};
    }
    car.live = true;
    return true;
}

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
        uint8_t r[HAPTIC_BYTES] = {0x32, 0x00, 0x91, 0x07, 0xFE, 0, 0, 0, 0, BUFFER, counter++, 0x92, 0x40};
        memcpy(r + 13, samples, FRAMES * 2);
        seal(r, sizeof r);
        return send(r, sizeof r);
    }
};

/// The launcher's test: a short drive through what the game will do.
void showcase(double at, Synth &synth, Kick &kick, double t, int &step) {
    Car car;
    car.live = true;
    car.wheels = 4;
    for (int i = 0; i < 4; i++) car.wheel[i] = {true, 0, 0, 1, 0, i & 1 ? 1.0f : -1.0f};
    auto floor_ = [&](int surface) {
        for (int i = 0; i < 4; i++) car.wheel[i].surface = surface;
    };
    car.throttle = at < 9 ? 1.0f : 0.0f;
    car.pace = float(std::min(1.0, at / 4.0));
    car.speed = 60 * car.pace;
    car.rpm = car.pace;
    static const char *parts[] = {"go on hardwood", "carpet", "plastic track, next gear", "jump and landing", "brakes and slide",
                                  "rail charge and shot", "explosion"};
    static const double from[] = {0, 2.5, 4.5, 6.5, 8.0, 9.5, 11.5};
    if (step < 7 && at >= from[step]) {
        printf("show %s\n", parts[step]);
        if (step == 0) synth.event("go", 1, 0);
        if (step == 6) {
            synth.event("boom", 1, -0.5f);
            kick_for("boom", 1, t, kick);
        }
        step++;
    }
    if (at > 2.5) floor_(1);
    if (at > 4.5) floor_(3), car.gear = 2;
    if (at > 6.5 && at < 7.3) {
        for (int i = 0; i < 4; i++) car.wheel[i].contact = false, car.wheel[i].travel = -0.5f;
        car.air = float(at - 6.5);
    }
    if (at > 8.0 && at < 9.5) {
        car.brake = 1, car.throttle = 0, car.skid = 0.8f;
        for (int i = 0; i < 4; i++) car.wheel[i].slip = 0.8f;
    }
    if (at >= 9.5) {
        car.speed = 0, car.pace = 0, car.rpm = 0;
        car.weapon = 2;
        car.firing = at < 10.8;
        car.charge = float(std::min(1.0, (at - 9.5) / 1.3));
        static bool shot = false;
        if (at >= 10.8 && !shot) {
            shot = true;
            synth.event("rail", 1, 0);
            kick_for("rail", 1, t, kick);
        }
    }
    synth.update(car, t);
}

int run(float gain, float scale, bool test) {
    setvbuf(stdout, nullptr, _IOLBF, 0);
    fcntl(STDIN_FILENO, F_SETFL, fcntl(STDIN_FILENO, F_GETFL) | O_NONBLOCK);
    setpriority(PRIO_PROCESS, 0, -10);  // the game must not starve the clock of the haptics
    Pad pad;
    Synth synth;
    Feel sent;
    Kick kick;
    std::string input;
    double next = now(), seek = 0, heard_at = now(), refresh = 0, started = now();
    int quiet = 100, step = 0;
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
            double at = t - started;
            if (at > 12.6) break;
            // As often as a game would.
            if (t - synth.updated > 1.0 / 30) showcase(at, synth, kick, t, step);
            heard_at = t;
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
                float a = 0, b = 0;
                Car car;
                if (line.size() > 2 && line[0] == 'S' && parse_car(line.c_str() + 2, car)) {
                    synth.update(car, now());
                    heard_at = now();
                } else if (sscanf(line.c_str(), "E %15s %f %f", kind, &a, &b) == 3) {
                    synth.event(kind, a, b);
                    kick_for(kind, a, now(), kick);
                } else if (line == "Z") {
                    synth.quiet();
                    kick = Kick{};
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

        Feel wanted = triggers_for(synth.car, kick, t, scale);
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
