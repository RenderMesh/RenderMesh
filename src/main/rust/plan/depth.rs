use crate::plan::Scene;
use crate::plan::lighting::Face;
use crate::plan::view::{Camera, View};
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{DVec3, Mat4};

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Request {
    faces: u32,
    changed: u32,
    instanced: u32,
    filters: u32,
}

#[derive(Clone, Copy, PartialEq, Pod, Zeroable)]
#[repr(C)]
struct Range {
    start: u32,
    count: u32,
}

fn camera_face(camera: &Camera) -> Face {
    let mut clip = camera.clip;
    for column in clip.as_chunks_mut::<4>().0 {
        column[2] = if camera.zero_to_one != 0 {
            column[3] - column[2]
        } else {
            -column[2]
        };
    }
    Face {
        origin: camera.origin,
        clip,
    }
}

pub fn prepare(input: &[u8], frame: &[u8], state: &mut [u8], target: &mut [u8]) -> Result<usize> {
    let scene = Scene::read(input, frame)?;
    let (header, rest) = state
        .split_at_mut_checked(size_of::<Request>())
        .ok_or(Error::Layout)?;
    let request = &mut write::<Request>(header)?[0];
    let count = request.faces as usize;
    if count > 16 {
        return Err(Error::Input);
    }
    let (faces, ranges) = rest
        .split_at_mut_checked(count * size_of::<Face>())
        .ok_or(Error::Layout)?;
    let local;
    let shadows = count != 0;
    let views = if shadows {
        read::<Face>(faces)?
    } else {
        local = [camera_face(scene.camera)];
        &local
    };
    let ranges = write::<Range>(ranges)?;
    if ranges.len() != scene.batches.len() * views.len() {
        return Err(Error::Layout);
    }
    let filtered = shadows && request.filters != 0;
    let stride = if filtered { 20 } else { 16 };
    let matrices = write::<f32>(target)?;
    let mut dirty = request.changed != 0;
    let mut instanced = false;
    let mut cursor = 0;
    for (face_index, face) in views.iter().enumerate() {
        let view = View::new(&Camera {
            clip: face.clip,
            origin: face.origin,
            ..*scene.camera
        });
        let clip = Mat4::from_cols_array(&face.clip);
        let origin = DVec3::from_array(face.origin);
        if !clip.is_finite() || !origin.is_finite() {
            return Err(Error::Input);
        }
        for (index, (batch, members)) in scene.groups().enumerate() {
            let previous = &mut ranges[face_index * scene.batches.len() + index];
            let start = cursor;
            if !shadows || batch.casts_shadow() {
                for instance in members {
                    if shadows && !instance.casts_shadow() {
                        continue;
                    }
                    let placement = view.place(batch, instance);
                    if placement.radius < 0.0
                        || !placement.radius.is_finite()
                        || !view.intersects(placement.center, placement.radius)
                    {
                        continue;
                    }
                    let Some(row) = matrices.get_mut(cursor * stride..(cursor + 1) * stride) else {
                        request.changed = 1;
                        let maximum =
                            scene.instances.len() * views.len() * stride * size_of::<f32>();
                        return if maximum > i32::MAX as usize {
                            Err(Error::Capacity)
                        } else {
                            Ok(maximum)
                        };
                    };
                    let basis = placement.axes.as_mat3();
                    let point = placement.offset.as_vec3();
                    let model = Mat4::from_cols(
                        basis.x_axis.extend(0.0),
                        basis.y_axis.extend(0.0),
                        basis.z_axis.extend(0.0),
                        point.extend(1.0),
                    );
                    let combined = (clip * model).to_cols_array();
                    let (matrix, optics) = row.split_at_mut(16);
                    if filtered {
                        let [r, g, b] = instance.tint;
                        let scale = placement.axes.determinant().abs().cbrt() as f32;
                        let value = [r, g, b, scale];
                        if optics != value {
                            optics.copy_from_slice(&value);
                            dirty = true;
                        }
                    }
                    if dirty || matrix != combined {
                        dirty = true;
                        matrix.copy_from_slice(&combined);
                    }
                    cursor += 1;
                }
            }
            let next = Range {
                start: start as u32,
                count: (cursor - start) as u32,
            };
            instanced |= next.count > 1;
            if next != *previous {
                *previous = next;
                dirty = true;
            }
        }
    }
    request.changed = u32::from(dirty);
    request.instanced = u32::from(instanced);
    Ok(cursor * stride * size_of::<f32>())
}

const _: () = assert!(size_of::<Range>() == 8);
const _: () = assert!(size_of::<Request>() == 16);

#[cfg(test)]
mod tests {
    use super::*;
    use crate::plan::view::{Batch, Instance};
    use bytemuck::{bytes_of, bytes_of_mut, cast_slice, cast_slice_mut};

    #[test]
    fn shadow_filters_track_tint_and_scale_without_changing_regular_depth() {
        let camera = Camera {
            clip: Mat4::IDENTITY.to_cols_array(),
            ..Camera::zeroed()
        };
        let batch = Batch {
            radius: 0.5,
            count: 2,
            flags: 4,
            ..Batch::zeroed()
        };
        let frame = [bytes_of(&camera), bytes_of(&batch)].concat();
        let face = Face {
            clip: camera.clip,
            origin: camera.origin,
        };
        let mut state = [0u64; 14];
        let bytes = bytes_of_mut(&mut state);
        bytes[16..104].copy_from_slice(bytes_of(&face));
        let mut items = [Instance {
            columns: [[2., 0., 0.], [0., -2., 0.], [0., 0., 2.], [0., 0., 0.]],
            tint: [0.5, 1., 0.25],
            flags: 1,
            ..Instance::zeroed()
        }; 2];
        items[1].tint = [1., 1., 1.];
        let mut output = [0f32; 48];
        bytes[0] = 1;
        bytes[4] = 1;
        assert_eq!(
            prepare(
                cast_slice(&items),
                &frame,
                bytes,
                cast_slice_mut(&mut output)
            )
            .unwrap(),
            128
        );
        assert_eq!(bytes[8], 1);
        bytes[4] = 0;
        bytes[12] = 1;
        assert_eq!(
            prepare(
                cast_slice(&items),
                &frame,
                bytes,
                cast_slice_mut(&mut output)
            )
            .unwrap(),
            160
        );
        assert_eq!(bytes[4], 1);
        assert_eq!(bytes[8], 1);
        bytes[4] = 0;
        assert_eq!(output[16..20], [0.5, 1., 0.25, 2.]);
        assert_eq!(output[36..40], [1., 1., 1., 2.]);
        prepare(
            cast_slice(&items),
            &frame,
            bytes,
            cast_slice_mut(&mut output),
        )
        .unwrap();
        assert_eq!(bytes[4], 0);
        items[0].tint = [0.125, 0., 1.];
        prepare(
            cast_slice(&items),
            &frame,
            bytes,
            cast_slice_mut(&mut output),
        )
        .unwrap();
        assert_eq!(bytes[4], 1);
        assert_eq!(output[16..19], items[0].tint);
    }
}
