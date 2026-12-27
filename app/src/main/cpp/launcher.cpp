// Loads a custom Vulkan driver (libadrenotools) and reports what a driver can do.
#define VK_NO_PROTOTYPES
#include <adrenotools/driver.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <vulkan/vulkan.h>

#include <cstdlib>
#include <cstring>
#include <sstream>
#include <string>
#include <vector>

// Russian on a Russian phone, English on any other; ProbeActivity sets the variable.
static const char *say(const char *ru, const char *en) {
    const char *lang = getenv("RUGBURN_LANG");
    return lang && !strncmp(lang, "ru", 2) ? ru : en;
}

extern "C" JNIEXPORT jlong JNICALL Java_dev_rugburn_android_Bridge_openDriver(
    JNIEnv *env, jclass, jstring hooks, jstring dir, jstring name) {
    const char *h = env->GetStringUTFChars(hooks, nullptr);
    const char *d = env->GetStringUTFChars(dir, nullptr);
    const char *n = env->GetStringUTFChars(name, nullptr);
    void *lib = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM, nullptr, h, d, n, nullptr, nullptr);
    if (!lib) __android_log_print(ANDROID_LOG_ERROR, "rugburn", "custom driver %s%s failed: %s", d, n, dlerror());
    env->ReleaseStringUTFChars(hooks, h);
    env->ReleaseStringUTFChars(dir, d);
    env->ReleaseStringUTFChars(name, n);
    return reinterpret_cast<jlong>(lib);
}

extern "C" JNIEXPORT jstring JNICALL Java_dev_rugburn_android_Bridge_probe(JNIEnv *env, jclass, jlong handle) {
    std::ostringstream out;
    void *lib = handle ? reinterpret_cast<void *>(handle) : dlopen("libvulkan.so", RTLD_NOW);
    auto gipa = lib ? reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(lib, "vkGetInstanceProcAddr")) : nullptr;
    if (!gipa) return env->NewStringUTF(say("Vulkan не найден", "Vulkan not found"));
    auto create = reinterpret_cast<PFN_vkCreateInstance>(gipa(VK_NULL_HANDLE, "vkCreateInstance"));
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.apiVersion = VK_API_VERSION_1_1;
    VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    info.pApplicationInfo = &app;
    VkInstance instance = VK_NULL_HANDLE;
    if (create(&info, nullptr, &instance) != VK_SUCCESS) return env->NewStringUTF(say("vkCreateInstance не удался", "vkCreateInstance failed"));
#define GET(f) auto f = reinterpret_cast<PFN_##f>(gipa(instance, #f))
    GET(vkEnumeratePhysicalDevices);
    GET(vkGetPhysicalDeviceProperties);
    GET(vkGetPhysicalDeviceFeatures);
    GET(vkEnumerateDeviceExtensionProperties);
    GET(vkDestroyInstance);
#undef GET
    uint32_t count = 0;
    vkEnumeratePhysicalDevices(instance, &count, nullptr);
    std::vector<VkPhysicalDevice> devices(count);
    vkEnumeratePhysicalDevices(instance, &count, devices.data());
    if (!count) out << say("Драйвер не видит видеочип.\n", "The driver does not see the GPU.\n");
    for (auto device : devices) {
        VkPhysicalDeviceProperties p;
        vkGetPhysicalDeviceProperties(device, &p);
        VkPhysicalDeviceFeatures f;
        vkGetPhysicalDeviceFeatures(device, &f);
        uint32_t n = 0;
        vkEnumerateDeviceExtensionProperties(device, nullptr, &n, nullptr);
        std::vector<VkExtensionProperties> ext(n);
        vkEnumerateDeviceExtensionProperties(device, nullptr, &n, ext.data());
        auto has = [&](const char *want) {
            for (auto &e : ext)
                if (!strcmp(e.extensionName, want)) return say("есть", "yes");
            return say("НЕТ", "NO");
        };
        out << p.deviceName << "\nVulkan " << VK_API_VERSION_MAJOR(p.apiVersion) << '.'
            << VK_API_VERSION_MINOR(p.apiVersion) << '.' << VK_API_VERSION_PATCH(p.apiVersion)
            << say("\nВерсия драйвера ", "\nDriver version ") << p.driverVersion
            << "\nray query: " << has("VK_KHR_ray_query")
            << "\nacceleration structure: " << has("VK_KHR_acceleration_structure")
            << say("\nсжатие текстур BC: ", "\nBC texture compression: ")
            << (f.textureCompressionBC ? say("есть", "yes") : say("НЕТ (игре оно нужно)", "NO (the game needs it)")) << "\n";
    }
    vkDestroyInstance(instance, nullptr);
    return env->NewStringUTF(out.str().c_str());
}
