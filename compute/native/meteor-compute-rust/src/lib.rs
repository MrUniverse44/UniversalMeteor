//! Experimental ABI v1 implementing exactly the Java integer terrain algorithm.
const MAX_POINTS: usize = 16_384;

#[unsafe(no_mangle)]
pub extern "C" fn meteor_compute_abi_version() -> i32 { 1 }

fn lattice(seed: u64, x: i64, z: i64, width: u64) -> u64 {
    let mut v = seed ^ (x as u64).wrapping_mul(0x9E3779B97F4A7C15)
                    ^ (z as u64).wrapping_mul(0xD1B54A32D192ED03);
    v = (v ^ (v >> 30)).wrapping_mul(0xBF58476D1CE4E5B9);
    v = (v ^ (v >> 27)).wrapping_mul(0x94D049BB133111EB);
    v ^= v >> 31;
    v % width
}

fn blend(a: u64, b: u64, fraction: u64, cell: u64) -> u64 {
    (a * (cell - fraction) + b * fraction) / cell
}

fn height(seed: u64, cell: u64, min: i32, max: i32, x: i32, z: i32) -> i32 {
    let (x, z, divisor) = (i64::from(x), i64::from(z), cell as i64);
    let (gx, gz) = (x.div_euclid(divisor), z.div_euclid(divisor));
    let (fx, fz) = (x.rem_euclid(divisor) as u64, z.rem_euclid(divisor) as u64);
    let width = (i64::from(max) - i64::from(min) + 1) as u64;
    let a = blend(lattice(seed, gx, gz, width), lattice(seed, gx + 1, gz, width), fx, cell);
    let b = blend(lattice(seed, gx, gz + 1, width), lattice(seed, gx + 1, gz + 1, width), fx, cell);
    (i64::from(min) + blend(a, b, fz, cell) as i64) as i32
}

/// ABI v1 statuses: 0 success, 1 invalid parameters, 2 invalid buffer shape/pointer,
/// 3 caught Rust panic. On failure discard output, which may be partially written.
///
/// # Safety
/// Caller must supply valid aligned readable 2*count i32 input and writeable count i32
/// output allocations, alive throughout the call, non-overlapping, with no concurrent
/// conflicting access. Numeric checks cannot verify arbitrary native pointer provenance.
/// No pointer escapes this call. Zero count needs no allocation.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn meteor_terrain_sample_v1(
    seed: i64, cell: i32, min: i32, max: i32,
    coordinates: *const i32, count: i32, result: *mut i32, result_capacity: i32
) -> i32 {
    if !(1..=4096).contains(&cell) || !(cell as u32).is_power_of_two()
        || min < -1_000_000 || max > 1_000_000 || min > max
        || count < 0 || count as usize > MAX_POINTS { return 1; }
    if result_capacity != count { return 2; }
    if count == 0 { return 0; }
    if coordinates.is_null() || result.is_null() || !coordinates.is_aligned() || !result.is_aligned() {
        return 2;
    }
    let n = count as usize;
    let read_start = coordinates.addr();
    let write_start = result.addr();
    let Some(read_end) = read_start.checked_add(n * 2 * size_of::<i32>()) else { return 2; };
    let Some(write_end) = write_start.checked_add(n * size_of::<i32>()) else { return 2; };
    if read_start < write_end && write_start < read_end { return 2; }
    // Validity of the allocation and the exclusion of concurrent conflicting accesses are caller obligations.
    match std::panic::catch_unwind(|| {
        let points = unsafe { std::slice::from_raw_parts(coordinates, n * 2) };
        let output = unsafe { std::slice::from_raw_parts_mut(result.cast::<std::mem::MaybeUninit<i32>>(), n) };
        for (point, out) in points.chunks_exact(2).zip(output) {
            out.write(height(seed as u64, cell as u64, min, max, point[0], point[1]));
        }
    }) {
        Ok(()) => 0, Err(_) => 3
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bounds_and_extrema() {
        for x in [i32::MIN, -4097, -1, 0, 1, 4096, i32::MAX] {
            for cell in [1, 16, 4096] {
                let h = height(u64::MAX, cell, -64, 319, x, i32::MAX);
                assert!((-64..=319).contains(&h));
                assert_eq!(height(42, cell, -1, -1, x, x), -1);
            }
        }
    }
    #[test]
    fn validates_and_samples() {
        let mut output = [0; 2];
        let input = [-1, -1, i32::MAX, i32::MIN];
        unsafe {
            assert_eq!(meteor_terrain_sample_v1(0, 3, 0, 100, input.as_ptr(), 2, output.as_mut_ptr(), 2), 1);
            assert_eq!(meteor_terrain_sample_v1(0, 4, 0, 100, input.as_ptr(), 2, output.as_mut_ptr(), 1), 2);
            assert_eq!(meteor_terrain_sample_v1(0, 4, 0, 100, std::ptr::null(), 2, output.as_mut_ptr(), 2), 2);
            assert_eq!(meteor_terrain_sample_v1(0, 4, 0, 100, input.as_ptr(), 2, output.as_mut_ptr(), 2), 0);
            assert_eq!(output, [height(0, 4, 0, 100, -1, -1), height(0, 4, 0, 100, i32::MAX, i32::MIN)]);
            assert_eq!(meteor_terrain_sample_v1(0, 4, 0, 100, std::ptr::null(), 0, std::ptr::null_mut(), 0), 0);
        }
    }
}
