use super::document::Document;
use super::materials::Materials;
use super::nodes::Nodes;
use crate::animation::sampling::Track;
use crate::formats::clip::{Clip, MaterialTrack};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use std::collections::{BTreeMap, HashMap};
use std::ops::Range;

type Channels = BTreeMap<usize, [Option<usize>; 4]>;

pub(super) struct Animations {
    pub active: Vec<bool>,
    clips: Vec<Channels>,
}

impl Animations {
    pub fn load(root: &Value) -> Result<Self> {
        let mut active = vec![false; root.list("nodes")?.len()];
        let mut clips = Vec::new();
        for animation in root.list("animations")? {
            let mut channels = Channels::new();
            for channel in animation.list("channels")? {
                let target = channel.required("target")?;
                let Some(node) = target.index_of("node")? else {
                    continue;
                };
                let flag = active.get_mut(node).ok_or(Error::Input)?;
                let slot = match target.text("path") {
                    Some("translation") => 0,
                    Some("rotation") => 1,
                    Some("scale") => 2,
                    Some("weights") => 3,
                    _ => continue,
                };
                *flag |= slot != 3;
                if channels.entry(node).or_default()[slot]
                    .replace(channel.id("sampler")?)
                    .is_some()
                {
                    return Err(Error::Input);
                }
            }
            clips.push(channels);
        }
        Ok(Self { active, clips })
    }

    pub fn emit(
        self,
        doc: &Document<'_>,
        scene: &mut Scene,
        nodes: &Nodes,
        morphs: &[Range<u32>],
        materials: &Materials,
    ) -> Result<()> {
        for (i, channels) in self.clips.into_iter().enumerate() {
            let animation = doc.root.entry("animations", i)?;
            let mut clip = Clip::default();
            let mut curves = HashMap::new();
            for (node, [translation, rotation, scale, weights]) in channels {
                let mut curve =
                    |clip: &mut Clip, id: Option<usize>, width: u32, scalar: bool| -> Result<u32> {
                        let Some(id) = id else { return Ok(0) };
                        if let Some(&(offset, stored, packed)) = curves.get(&id) {
                            if width != stored || packed != scalar {
                                return Err(Error::Input);
                            }
                            return Ok(offset);
                        }
                        let sampler = animation.entry("samplers", id)?;
                        let offset = read(doc, clip, sampler, width, scalar)?;
                        curves.insert(id, (offset, width, scalar));
                        Ok(offset)
                    };
                let range = &morphs[node];
                if weights.is_some() && !range.is_empty() {
                    let width = range.end - range.start;
                    let offset = curve(&mut clip, weights, width, true)?;
                    clip.morphs.push([range.start, width, offset]);
                }
                if nodes.targets[node].is_empty()
                    || (translation.is_none() && rotation.is_none() && scale.is_none())
                {
                    continue;
                }
                let source = doc.root.entry("nodes", node)?;
                if source.get("matrix").is_some() {
                    return Err(Error::Input);
                }
                let keys = [
                    curve(&mut clip, translation, 3, false)?,
                    curve(&mut clip, rotation, 4, false)?,
                    curve(&mut clip, scale, 3, false)?,
                ];
                let offset = source.vec_or("translation", [0.0; 3])?;
                let orientation = source.vec_or("rotation", [0.0, 0.0, 0.0, 1.0])?;
                let stretch = source.vec_or("scale", [1.0; 3])?;
                for &id in &nodes.targets[node] {
                    clip.joints
                        .push(Track::new(id, keys, offset, orientation, stretch)?);
                }
            }
            let mut seen = HashMap::new();
            for channel in animation.list("channels")? {
                let target = channel.required("target")?;
                if target.text("path") != Some("pointer") {
                    continue;
                }
                let pointer = target
                    .extension("KHR_animation_pointer")
                    .and_then(|v| v.text("pointer"))
                    .ok_or(Error::Input)?;
                let Some(suffix) = pointer.strip_prefix("/materials/") else {
                    continue;
                };
                let (id, path) = suffix.split_once('/').ok_or(Error::Input)?;
                let id = id.parse::<usize>().map_err(|_| Error::Input)?;
                let source = doc.root.entry("materials", id)?;
                let Some(indices) = materials.material_indices(id) else {
                    continue;
                };
                let Some(width) = material_width(path) else {
                    continue;
                };
                let sampler = animation.entry("samplers", channel.id("sampler")?)?;
                let start = clip.pool.len();
                let key = read(doc, &mut clip, sampler, width, false)?;
                let curve = seen.entry((id, path)).or_insert(start..clip.pool.len());
                if curve.start != start {
                    if clip.pool[(*curve).clone()] != clip.pool[start..] {
                        return Err(Error::Input);
                    }
                    clip.pool.truncate(start);
                    continue;
                }
                let [r, g, b] = source.vec_or("emissiveFactor", [0.; 3])?;
                let strength = source
                    .extension("KHR_materials_emissive_strength")
                    .map_or(Ok(1.), |v| v.float("emissiveStrength", 1.))?;
                let path = scene.label(path)?;
                for &material in indices {
                    clip.materials.push(MaterialTrack {
                        material,
                        path,
                        width,
                        key,
                        emission: [r, g, b, strength],
                    });
                }
            }
            let name = match animation.text("name") {
                Some(s) => scene.label(s)?,
                None => scene.label(&format!("animation_{i}"))?,
            };
            clip.finish(scene, name)?;
        }
        Ok(())
    }
}

fn material_width(path: &str) -> Option<u32> {
    if let Some((map, parameter)) = path.split_once("/extensions/KHR_texture_transform/") {
        if !map.ends_with("Texture") {
            return None;
        }
        return match parameter {
            "offset" | "scale" => Some(2),
            "rotation" => Some(1),
            _ => None,
        };
    }
    match path {
        "pbrMetallicRoughness/baseColorFactor" => Some(4),
        "extensions/KHR_materials_scatter/multiscatterColorFactor"
        | "emissiveFactor"
        | "extensions/KHR_materials_specular/specularColorFactor"
        | "extensions/KHR_materials_sheen/sheenColorFactor"
        | "extensions/KHR_materials_diffuse_transmission/diffuseTransmissionColorFactor"
        | "extensions/KHR_materials_volume/attenuationColor" => Some(3),
        "pbrMetallicRoughness/metallicFactor"
        | "pbrMetallicRoughness/roughnessFactor"
        | "alphaCutoff"
        | "normalTexture/scale"
        | "occlusionTexture/strength"
        | "extensions/KHR_materials_retroreflection/retroreflectionFactor"
        | "extensions/KHR_materials_scatter/scatterStrengthFactor"
        | "extensions/KHR_materials_scatter/scatterAnisotropy"
        | "extensions/KHR_materials_ior/ior"
        | "extensions/KHR_materials_specular/specularFactor"
        | "extensions/KHR_materials_emissive_strength/emissiveStrength"
        | "extensions/KHR_materials_clearcoat/clearcoatFactor"
        | "extensions/KHR_materials_clearcoat/clearcoatRoughnessFactor"
        | "extensions/KHR_materials_clearcoat/clearcoatNormalTexture/scale"
        | "extensions/KHR_materials_anisotropy/anisotropyRotation"
        | "extensions/KHR_materials_anisotropy/anisotropyStrength"
        | "extensions/KHR_materials_sheen/sheenRoughnessFactor"
        | "extensions/KHR_materials_iridescence/iridescenceFactor"
        | "extensions/KHR_materials_iridescence/iridescenceIor"
        | "extensions/KHR_materials_iridescence/iridescenceThicknessMinimum"
        | "extensions/KHR_materials_iridescence/iridescenceThicknessMaximum"
        | "extensions/KHR_materials_diffuse_transmission/diffuseTransmissionFactor"
        | "extensions/KHR_materials_transmission/transmissionFactor"
        | "extensions/KHR_materials_dispersion/dispersion"
        | "extensions/KHR_materials_volume/thicknessFactor"
        | "extensions/KHR_materials_volume/attenuationDistance" => Some(1),
        _ => None,
    }
}

fn read(
    doc: &Document<'_>,
    clip: &mut Clip,
    sampler: &Value,
    width: u32,
    scalar: bool,
) -> Result<u32> {
    let input = doc.accessor(sampler.id("input")?)?;
    let output = doc.accessor(sampler.id("output")?)?;
    let mode = match sampler.text("interpolation") {
        Some("STEP") => 0,
        Some("LINEAR") | None => 1,
        Some("CUBICSPLINE") => 2,
        _ => return Err(Error::Input),
    };
    let count = input.layout.count;
    let rows = u64::from(count) * if mode == 2 { 3 } else { 1 };
    if input.width() != 1
        || (mode == 2 && count == 1)
        || output.width() != if scalar { 1 } else { width }
        || rows.checked_mul(u64::from(width))
            != Some(u64::from(output.layout.count) * u64::from(output.width()))
    {
        return Err(Error::Input);
    }
    let start = clip.pool.len();
    let n = 4 + count as usize + output.layout.count as usize * output.width() as usize;
    if start + n > i32::MAX as usize / 4 {
        return Err(Error::Capacity);
    }
    clip.pool.try_reserve(n).map_err(|_| Error::Capacity)?;
    clip.pool.extend([count, width, mode, 0]);
    let mut last = -1.0;
    for i in 0..count {
        let [t] = input.vector(i)?;
        if t < 0.0 || t <= last {
            return Err(Error::Input);
        }
        last = t;
        clip.pool.push(t.to_bits());
    }
    clip.duration = clip.duration.max(last);
    for i in 0..output.layout.count {
        match output.width() {
            1 => clip.pool.push(output.vector::<1>(i)?[0].to_bits()),
            2 => clip.pool.extend(output.vector::<2>(i)?.map(f32::to_bits)),
            3 => clip.pool.extend(output.vector::<3>(i)?.map(f32::to_bits)),
            4 => clip.pool.extend(output.vector::<4>(i)?.map(f32::to_bits)),
            _ => return Err(Error::Input),
        }
    }
    Ok(start as u32 + 1)
}

#[cfg(test)]
mod tests {
    use crate::formats::gltf::decode;
    use crate::formats::resources::Resources;
    use crate::formats::scene::Scene;

    const GLTF: &str = r#"{
            "asset":{"version":"2.0"},
            "extensionsUsed":["KHR_animation_pointer","KHR_texture_transform"],
            "buffers":[{"uri":"test.bin","byteLength":60}],
            "bufferViews":[{"buffer":0,"byteLength":60}],
            "accessors":[
                {"bufferView":0,"componentType":5126,"type":"VEC3","count":3},
                {"bufferView":0,"byteOffset":36,"componentType":5126,"type":"SCALAR","count":2},
                {"bufferView":0,"byteOffset":44,"componentType":5126,"type":"VEC2","count":2},
                {"bufferView":0,"componentType":5126,"type":"VEC2","count":3}
            ],
            "materials":[{},{"pbrMetallicRoughness":{"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0,0]}}}}}],
            "images":[{"uri":"test.png"}],
            "textures":[{"source":0}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":3},"material":1}]}],
            "nodes":[{"mesh":0}],
            "animations":[{
                "samplers":[{"input":1,"output":2}],
                "channels":[{"sampler":0,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":"/materials/1/pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset"}}}}]
            }]
        }"#;

    fn decode_clip(gltf: &str) -> crate::schema::Result<Scene> {
        let values = [
            0f32, 0., 0., 1., 0., 0., 0., 1., 0., 0., 2., 0., 0., 1., 0.5,
        ];
        let mut resources = Resources::default();
        resources
            .documents
            .insert("test.bin", bytemuck::cast_slice(&values));
        resources.documents.insert("test.png", &[1]);
        let mut scene = Scene::default();
        decode(8, gltf.as_bytes(), resources, None, &mut scene)?;
        Ok(scene)
    }

    #[test]
    fn a_material_only_clip_keeps_its_duration() {
        let scene = decode_clip(GLTF).unwrap();
        assert_eq!(scene.animations.get(2).copied(), Some(2f32.to_bits()));
    }

    #[test]
    fn volume_preserves_mesh_distance_and_shares_animated_curves() {
        let nodes = r#""nodes":[
            {"mesh":0,"scale":[0.25,0.25,0.25]},
            {"mesh":0,"translation":[3,4,5],"scale":[0.25,0.25,0.25]},
            {"mesh":0,"matrix":[0,-2,0,0, -3,0,0,0, 0,0,4,0, 0,0,0,1]},
            {"mesh":0,"scale":[0.25,0.25,0.25]}]"#;
        let geometry = GLTF.replace(r#""nodes":[{"mesh":0}]"#, nodes);
        let flat = decode_clip(&geometry).unwrap();
        assert_eq!(flat.materials.len(), 1);
        assert_eq!(flat.animations[8], 1);
        let volume = geometry.replace(
            r#""pbrMetallicRoughness":{"#,
            r#""extensions":{"KHR_materials_transmission":{"transmissionFactor":1},
            "KHR_materials_volume":{"thicknessFactor":2,"attenuationDistance":7}},
            "pbrMetallicRoughness":{"#,
        );
        let scene = decode_clip(&volume).unwrap();
        assert_eq!(scene.materials.len(), 2);
        assert_eq!(scene.animations[8], 2);
        assert_eq!([scene.animations[9], scene.animations[17]], [0, 1]);
        assert_eq!(scene.animations[27], scene.animations[28]);
        let first = scene.materials[0].surface as usize - 1;
        let second = scene.materials[1].surface as usize - 1;
        let ray = glam::Vec3::new(1., 2., 3.);
        for (record, expected) in [
            (&scene.layers[first..second], ray * 4.),
            (
                &scene.layers[second..],
                glam::Vec3::new(-1., -1. / 3., 0.75),
            ),
        ] {
            let offset = record.len() - 9;
            assert_eq!(record[offset - 6], 2f32.to_bits());
            assert_eq!(record[offset - 1], 7f32.to_bits());
            let values: [u32; 9] = record[offset..].try_into().unwrap();
            let inverse = glam::Mat3::from_cols_array(&values.map(f32::from_bits));
            assert!((inverse * ray).abs_diff_eq(expected, 1e-6));
        }
    }

    #[test]
    fn matching_duplicate_targets_collapse_but_conflicting_curves_fail() {
        let channel = GLTF
            .split_once("\"channels\":[")
            .unwrap()
            .1
            .split_once(']')
            .unwrap()
            .0;
        let second = channel.replace("\"sampler\":0", "\"sampler\":1");
        let both = GLTF
            .replace(channel, &format!("{channel},{second}"))
            .replace("\"output\":2}", "\"output\":2},{\"input\":1,\"output\":2}");
        let scene = decode_clip(&both).unwrap();
        assert_eq!(scene.animations, decode_clip(GLTF).unwrap().animations);
        let conflict = both.replace(
            "\"output\":2}]",
            "\"output\":2,\"interpolation\":\"STEP\"}]",
        );
        assert!(decode_clip(&conflict).is_err());
    }
}
