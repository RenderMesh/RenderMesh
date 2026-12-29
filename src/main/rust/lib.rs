mod animation;
mod bake;
mod formats;
mod geometry;
mod physics;
mod plan;
mod schema;
mod world;

use schema::{Error, Result};

const ABI_VERSION: u32 = 6;

#[unsafe(no_mangle)]
extern "C" fn abi_version() -> u32 {
    ABI_VERSION
}

fn status(result: Result<usize>) -> i64 {
    match result {
        Ok(n) => n as i64,
        Err(Error::Input) => -1,
        Err(Error::Layout) => -2,
        Err(Error::Capacity) => -3,
        Err(Error::Unsupported) => -4,
    }
}

unsafe fn input<'a>(ptr: *const u8, size: usize) -> &'a [u8] {
    if size == 0 {
        &[]
    } else {
        unsafe { std::slice::from_raw_parts(ptr, size) }
    }
}

unsafe fn output<'a>(ptr: *mut u8, size: usize) -> &'a mut [u8] {
    if size == 0 {
        &mut []
    } else {
        unsafe { std::slice::from_raw_parts_mut(ptr, size) }
    }
}

fn valid(data: *const u8, size: usize) -> bool {
    size == 0
        || (!data.is_null()
            && size <= isize::MAX as usize
            && data.addr().checked_add(size).is_some())
}

fn overlaps(a: *const u8, n: usize, b: *const u8, m: usize) -> bool {
    n != 0 && m != 0 && a.addr() < b.addr() + m && b.addr() < a.addr() + n
}

macro_rules! streams {
    ($name:ident, $kernel:expr, $( $data:ident: $size:ident ),+ $(,)?;
        $( $target:ident: $capacity:ident ),+ $(,)?) => {
        #[unsafe(no_mangle)]
        unsafe extern "C" fn $name(
            $($data: *const u8, $size: usize,)+
            $($target: *mut u8, $capacity: usize,)+
        ) -> i64 {
            std::panic::catch_unwind(|| {
                let sources = [$(($data, $size)),+];
                let targets = [$(($target.cast_const(), $capacity)),+];
                if sources.iter().chain(&targets).any(|&(p, n)| !valid(p, n)) {
                    return status(Err(Error::Layout));
                }
                for (i, &(destination, capacity)) in targets.iter().enumerate() {
                    if sources.iter().chain(&targets[..i]).any(|&(p, n)| overlaps(p, n, destination, capacity)) {
                        return status(Err(Error::Layout));
                    }
                }
                unsafe {
                    status(($kernel)(sources.map(|(p, n)| input(p, n)), $(output($target, $capacity)),+))
                }
            }).unwrap_or(-5)
        }
    };
}

macro_rules! export {
    ($name:ident, $kernel:path) => {
        streams!($name, |[a, b, meta]: [&[u8]; 3], out| $kernel(a, b, meta, out),
            data: size, second: second_size, meta: meta_size; destination: capacity);
    };
    ($name:ident, $kernel:path, mut) => {
        streams!($name, |[a, b]: [&[u8]; 2], meta, out| $kernel(a, b, meta, out),
            data: size, second: second_size; meta: meta_size, destination: capacity);
    };
}

export!(optimize_indices, bake::index_buffer);
export!(pack_vertices, bake::compact);
export!(write_indices, bake::sequence);
export!(pack_meshlets, bake::meshlets::pack);
fn import(data: &[u8], resources: &[u8], meta: &[u8], target: &mut [u8]) -> Result<usize> {
    let (format, options) = meta.split_first_chunk::<4>().ok_or(Error::Layout)?;
    let format = u32::from_le_bytes(*format);
    let variant = if options.is_empty() {
        None
    } else {
        Some(
            std::str::from_utf8(options.strip_prefix(&[1]).ok_or(Error::Layout)?)
                .map_err(|_| Error::Input)?,
        )
    };
    let dest = schema::write::<u64>(target)?;
    if dest.is_empty() {
        return Err(Error::Layout);
    }
    let mut offset = 0;
    let asset = formats::scene::Asset::decode(format, data, resources, variant, &mut offset);
    dest[0] = offset.min(data.len()) as u64;
    let mut asset = Box::new(asset?);
    asset.describe(dest)?;
    dest[0] = Box::into_raw(asset).expose_provenance() as u64;
    Ok(target.len())
}

#[unsafe(no_mangle)]
unsafe extern "C" fn release_scene(handle: *mut formats::scene::Asset) {
    if !handle.is_null() {
        drop(unsafe { Box::from_raw(handle) });
    }
}

export!(scene_resources, formats::resources::list);
export!(import_scene, import);
export!(collada_floats, formats::collada::floats);
export!(collada_indices, formats::collada::integers);
streams!(collada_binding, formats::collada::skin::bind,
    layout: layout_bytes, counts: count_bytes, indices: index_bytes, joints: joint_bytes, weights: weight_bytes;
    target: target_bytes,
);
streams!(collada_weights, formats::collada::skin::expand,
    binding: binding_bytes, points: point_bytes, layout: layout_bytes;
    weights: weight_bytes, extra: extra_bytes,
);
streams!(collada_primitive, formats::collada::assemble,
    layout: layout_bytes, faces: face_bytes, counts: count_bytes, positions: position_bytes,
    normals: normal_bytes, uv: uv_bytes, colors: color_bytes;
    vertices: vertex_bytes, indices: index_bytes, mapping: mapping_bytes,
);
export!(tessellate_polygon, formats::polygon::triangulate);
export!(narrow_indices, bake::narrow);
export!(texture_extent, formats::texture::dimensions);
export!(texture_channels, formats::texture::channels);
export!(material_layer, formats::texture::layer);
streams!(tessellate_surface, formats::surface::revolution::generate,
    contours: contour_bytes, counts: count_bytes, layout: layout_bytes;
    vertices: vertex_bytes, indices: index_bytes,
);
export!(decode_texture, formats::texture::decode);
export!(inspect_texture, formats::texture::inspect);
export!(opaque_texture, formats::texture::opaque);
export!(plan_textures, formats::texture::staging::plan);
export!(decode_textures, formats::texture::staging::decode, mut);
export!(apply_palette, formats::texture::palette::apply);
export!(plan_draws, plan::draw::prepare);
export!(plan_entity_draws, plan::entity::prepare, mut);
export!(entity_views, plan::entity::views);
export!(project_detail, plan::entity::project_detail);
streams!(reduce_detail, geometry::detail::reduce,
    vertices: vertex_bytes, corners: corner_bytes, weights: weight_bytes, indices: index_bytes, sections: section_bytes;
    target: target_bytes,
);
export!(plan_pose_atlas, plan::entity::atlas);
export!(plan_instances, plan::prepare, mut);
export!(plan_depth, plan::depth::prepare, mut);
export!(plan_sky, plan::sky::prepare, mut);
export!(plan_capture, plan::capture::prepare, mut);
export!(locate_blocks, plan::blocks::locate);
export!(encode_section, plan::blocks::section, mut);
export!(index_blocks, plan::blocks::index);
export!(block_camera, plan::blocks::camera);
export!(plan_lights, plan::lighting::prepare, mut);
export!(plan_emitters, plan::emission::prepare, mut);
export!(emission_views, plan::emission::views);
export!(sample_tracks, animation::sampling::sample, mut);
export!(solve_pose, animation::solve, mut);
export!(joint_boxes, animation::bounds::build);
export!(skin_bounds, animation::bounds);
export!(pack_joints, animation::pack);
export!(prepare_rig, physics::rigid::prepare);
export!(step_rig, physics::rigid::step, mut);
export!(rig_storage, physics::rigid::compute::storage, mut);
export!(rig_dispatches, physics::rigid::compute::dispatches);
export!(collect_rig, physics::rigid::compute::collect, mut);
streams!(rig_frame, physics::rigid::compute::upload,
    frame: frame_bytes, palette: palette_bytes, impulses: impulse_bytes;
    state: state_bytes, target: target_bytes,
);
export!(push_body, physics::rigid::push);
export!(build_constraints, physics::build);
export!(cloth_storage, physics::compute::storage);
export!(cloth_dispatches, physics::compute::dispatches);
streams!(cloth_frame, physics::compute::upload,
    layout: layout_bytes, particles: particle_bytes, pins: pin_bytes, scene: scene_bytes;
    target: target_bytes,
);
export!(step_cloth, physics::step, mut);
export!(build_entity, geometry::build, mut);
export!(ordered_entity_rows, geometry::ordered_rows);
export!(pack_entity, geometry::pack);
export!(entity_weights, geometry::skin::entity_weights);
export!(entity_faces, geometry::skin::entity_faces);
export!(plan_skin, geometry::skin::plan);
export!(pack_skin, geometry::skin::pack, mut);
streams!(deform_attributes, animation::deform::attributes,
    vertices: vertex_bytes, ranges: range_bytes, deltas: delta_bytes, attributes: attribute_bytes, weights: weight_bytes;
    destination: capacity,
);
streams!(deform_vertices, animation::deform::apply,
    vertices: vertex_bytes,
    weights: weight_bytes,
    extra: extra_bytes,
    modes: mode_bytes,
    ranges: range_bytes,
    deltas: delta_bytes,
    directions: direction_bytes,
    surface_indices: index_bytes,
    surface: surface_bytes,
    palette: palette_bytes,
    rotations: rotation_bytes,
    frame: frame_bytes;
    destination: capacity,
);
streams!(bake_morph_channels, bake::morphs::bake_channels,
    ends: end_bytes, offsets: offset_bytes, vectors: vector_bytes, colors: color_bytes;
    ranges: range_bytes, deltas: delta_bytes, directions: direction_bytes, attributes: attribute_bytes, radii: radius_bytes,
);
streams!(bake_morphs, bake::morphs::bake,
    ends: end_bytes, offsets: offset_bytes, vectors: vector_bytes;
    ranges: range_bytes, deltas: delta_bytes, directions: direction_bytes, radii: radius_bytes,
);

#[cfg(test)]
mod tests {
    use super::*;
    use std::ptr::null;

    #[test]
    fn read_only_aliasing_is_legal_but_every_writable_range_must_be_exclusive() {
        let mut words = [0u32; 8];
        for at in 0..=16 {
            words[..2].copy_from_slice(&[17, 4]);
            let header = words.as_mut_ptr().cast::<u8>();
            let result =
                unsafe { write_indices(header, 8, header, 8, header, 8, header.add(at), 8) };
            if matches!(at, 8 | 12 | 16) {
                assert_eq!(result, 8);
                assert_eq!(words[at / 4..at / 4 + 2], [17, 18]);
            } else {
                assert_eq!(result, -2);
                assert_eq!(words[..2], [17, 4]);
            }
        }
        let mut parts = [3u32, 0, 0];
        let mut width = [4u32, 0, 0];
        let mut indices = [0u32, 1, 2];
        let mut ranges = [0u32; 3];
        let input = parts.as_mut_ptr().cast::<u8>();
        let format = width.as_mut_ptr().cast::<u8>();
        let ids = indices.as_mut_ptr().cast::<u8>();
        let out = ranges.as_mut_ptr().cast::<u8>();
        for (meta, dest) in [
            (input, out),
            (format, out),
            (ids, input),
            (ids, format),
            (ids, ids),
        ] {
            let result = unsafe { plan_entity_draws(input, 8, format, 4, meta, 12, dest, 12) };
            assert_eq!(result, -2);
        }
        assert_eq!(
            unsafe { plan_entity_draws(input, 8, format, 4, ids, 12, out, 12) },
            1
        );
        assert_eq!(ranges, [0, 0, 3]);
    }

    #[test]
    fn a_null_address_requires_an_empty_buffer() {
        let mut header = [0u32, 2];
        let mut target = [0u16; 3];
        let mut run = |size| unsafe {
            write_indices(
                null(),
                size,
                null(),
                0,
                header.as_mut_ptr().cast(),
                8,
                target.as_mut_ptr().cast(),
                6,
            )
        };
        assert_eq!(run(1), -2);
        assert_eq!(run(0), 6);
        assert_eq!(target, [0, 1, 2]);
    }
}
