#ifndef METEOR_COMPUTE_H
#define METEOR_COMPUTE_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
/* Signed native-endian integers; ABI 1. Counts are points and i32 output elements.
   coordinates = interleaved X,Z (2*count elements); result_capacity = count.
   Non-overlapping caller-owned allocations; no pointer retained.
   Status: 0 success, 1 parameters, 2 buffer shape/pointer, 3 caught panic. */
int32_t meteor_compute_abi_version(void);
int32_t meteor_terrain_sample_v1(int64_t seed, int32_t cell, int32_t min,
    int32_t max, const int32_t *coordinates, int32_t count, int32_t *result,
    int32_t result_capacity);
#ifdef __cplusplus
}
#endif
#endif
