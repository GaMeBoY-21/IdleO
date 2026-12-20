/* idleo-gpu-scrub: writes zeros over all the free memory of every GPU, so nothing one session left there can be read by the
 * next (ADR 0081). It runs in the GPU-check image, in the same sandbox as a job, after every session that had the GPU.
 *
 * C, because it calls the NVIDIA driver's own library, which Linux programs only reach through C; it needs no CUDA toolkit:
 * the driver's libcuda.so.1 is put in the container with the GPU, and the few functions used are declared here.
 *
 * It prints one line, `cleared <bytes> of <bytes> on <count> GPU(s)`, and exits 0 only when, on every GPU, it went on until
 * the driver had no more memory to give. Anything else is one line saying what went wrong, and exit 1. */
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>

typedef int Result;
typedef int Device;
typedef void *Context;
typedef unsigned long long Pointer;

static Result (*init)(unsigned int);
static Result (*device_count)(int *);
static Result (*device_get)(Device *, int);
static Result (*device_total)(size_t *, Device);
static Result (*context_create)(Context *, unsigned int, Device);
static Result (*context_destroy)(Context);
static Result (*memory_info)(size_t *, size_t *);
static Result (*allocate)(Pointer *, size_t);
static Result (*release)(Pointer);
static Result (*fill)(Pointer, unsigned int, size_t);
static Result (*synchronise)(void);

#define MIB ((size_t)1 << 20)
#define LARGEST (512 * MIB)
#define SMALLEST (2 * MIB)
/* Enough for 64 GiB in the smallest blocks; a laptop's GPU takes a few dozen large ones. */
#define MOST_BLOCKS 32768

static int failed(const char *what, Result code) {
    printf("%s failed (CUDA error %d)\n", what, code);
    return 1;
}

static int find(void *library, const char *name, void *function) {
    void *symbol = dlsym(library, name);
    if (symbol == NULL) {
        printf("the driver's library has no %s\n", name);
        return 1;
    }
    *(void **)function = symbol;
    return 0;
}

/* Takes the GPU's memory block by block, writing zeros over each, until the driver has none left to give. WDDM may hand out
 * the laptop's own memory once the GPU's is full, so it never takes more than the GPU has. */
static int clear(Device device, size_t *cleared, size_t *was_free) {
    static Pointer blocks[MOST_BLOCKS];
    Context context;
    Result code;
    size_t total = 0, free_now = 0, all = 0, taken = 0, size = LARGEST;
    int count = 0, status = 0;
    if ((code = device_total(&total, device)) != 0) return failed("reading the GPU's size", code);
    if ((code = context_create(&context, 0, device)) != 0) return failed("opening the GPU", code);
    if ((code = memory_info(&free_now, &all)) != 0) return failed("reading the GPU's free memory", code);
    *was_free += free_now;
    while (size >= SMALLEST && count < MOST_BLOCKS) {
        if (taken + size > total) {
            size /= 2;
            continue;
        }
        if (allocate(&blocks[count], size) != 0) {
            size /= 2;
            continue;
        }
        code = fill(blocks[count], 0, size / 4);
        count++;
        if (code != 0) {
            status = failed("writing zeros", code);
            break;
        }
        taken += size;
    }
    if ((code = synchronise()) != 0 && status == 0) status = failed("waiting for the GPU", code);
    while (count > 0) release(blocks[--count]);
    context_destroy(context);
    *cleared += taken;
    if (status == 0 && taken == 0) {
        printf("the GPU gave no memory to clear\n");
        status = 1;
    }
    return status;
}

int main(void) {
    void *cuda = dlopen("libcuda.so.1", RTLD_NOW);
    Result code;
    int count = 0;
    size_t cleared = 0, was_free = 0;
    if (cuda == NULL) {
        printf("the NVIDIA driver's library isn't here\n");
        return 1;
    }
    if (find(cuda, "cuInit", &init) || find(cuda, "cuDeviceGetCount", &device_count) || find(cuda, "cuDeviceGet", &device_get) ||
        find(cuda, "cuDeviceTotalMem_v2", &device_total) || find(cuda, "cuCtxCreate_v2", &context_create) ||
        find(cuda, "cuCtxDestroy_v2", &context_destroy) || find(cuda, "cuMemGetInfo_v2", &memory_info) ||
        find(cuda, "cuMemAlloc_v2", &allocate) || find(cuda, "cuMemFree_v2", &release) ||
        find(cuda, "cuMemsetD32_v2", &fill) || find(cuda, "cuCtxSynchronize", &synchronise))
        return 1;
    if ((code = init(0)) != 0) return failed("starting CUDA", code);
    if ((code = device_count(&count)) != 0) return failed("counting the GPUs", code);
    if (count == 0) {
        printf("no GPU is visible\n");
        return 1;
    }
    for (int i = 0; i < count; i++) {
        Device device;
        if ((code = device_get(&device, i)) != 0) return failed("finding the GPU", code);
        if (clear(device, &cleared, &was_free) != 0) return 1;
    }
    printf("cleared %zu of %zu on %d GPU(s)\n", cleared, was_free, count);
    return 0;
}
