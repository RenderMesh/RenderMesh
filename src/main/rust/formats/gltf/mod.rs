mod accessor;
mod compressed;
mod document;
pub(crate) use document::dependencies;
mod morphs;
mod topology;

mod vertices;
mod weights;

mod anchors;
mod animation;
mod geometry;
mod materials;
mod nodes;
mod textures;
mod vrm;

use crate::formats::json::*;
use crate::formats::resources::Resources;
use crate::formats::scene::Scene;
use crate::formats::transform::Transform;
use crate::schema::Result;
use document::Document;
use geometry::Geometry;
use glam::Mat4;

pub(crate) fn decode(
    format: u32,
    data: &[u8],
    resources: Resources<'_>,
    variant: Option<&str>,
    scene: &mut Scene,
) -> Result<()> {
    let doc = Document::open(data, format, resources)?;
    let root = &doc.root;
    let roles = if format == 10 {
        vrm::roles(root)?
    } else {
        Default::default()
    };
    let mut geometry = Geometry {
        doc: &doc,
        materials: materials::Materials::new(root, scene, variant)?,
        assembly: Default::default(),
        remap: Vec::new(),
    };
    let definitions = root.list("nodes")?;
    let identity = Transform::new(Mat4::IDENTITY, true);
    if definitions.is_empty() {
        for id in 0..root.list("meshes")?.len() {
            geometry.emit(scene, id, identity, None, None)?;
        }
    } else {
        let mut nodes = nodes::Nodes::load(root)?;
        let animations = animation::Animations::load(root)?;
        nodes.skins(&doc, scene, &roles, &animations.active)?;
        let mut morphs = vec![0..0; definitions.len()];
        for (id, node) in definitions.iter().enumerate() {
            let Some(world) = nodes.worlds[id] else {
                continue;
            };
            let parent = if scene.rig.bones.is_empty() {
                -1
            } else {
                nodes.closest(Some(id))
            };
            anchors::attach(root, scene, node, world.matrix, parent)?;
            let Some(mesh) = node.index_of("mesh")? else {
                continue;
            };
            let binding = nodes.binding(scene, node, parent)?;
            let transform = if binding.is_some_and(|b| b.size > 0) {
                identity
            } else {
                Transform::new(world.matrix, world.orthogonal)
            };
            let first = scene.rig.targets.len() as u32;
            geometry.emit(scene, mesh, transform, binding, Some(node))?;
            morphs[id] = first..scene.rig.targets.len() as u32;
        }
        animations.emit(&doc, scene, &nodes, &morphs, &geometry.materials)?;
        if !roles.is_empty() && !scene.rig.targets.is_empty() {
            vrm::expressions(root, scene, &morphs)?;
        }
    }
    let rig = &mut scene.rig;
    let n = scene.vertices.len();
    if !rig.tangents.is_empty() {
        rig.tangents.resize(n, [0; 4]);
    }
    if !rig.uv.is_empty() {
        rig.uv.resize(n, [0.0; 2]);
    }
    if !rig.weights.is_empty() {
        rig.weights.resize(n, [0; 4]);
    }
    if !rig.directions.is_empty() {
        rig.directions.resize(rig.offsets.len(), [0; 8]);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const SHARED: &[u8] = br#"{
        "asset":{"version":"2.0"},
        "buffers":[{"uri":"mesh.bin","byteLength":54}],
        "bufferViews":[{"buffer":0,"byteLength":48},{"buffer":0,"byteOffset":48,"byteLength":6}],
        "accessors":[
            {"bufferView":0,"componentType":5126,"type":"VEC3","count":4},
            {"bufferView":1,"componentType":5121,"type":"SCALAR","count":3},
            {"bufferView":1,"byteOffset":3,"componentType":5121,"type":"SCALAR","count":3}
        ],
        "meshes":[
            {"primitives":[{"attributes":{"POSITION":0},"indices":1,"targets":[{"POSITION":0}]}]},
            {"primitives":[{"attributes":{"POSITION":0},"indices":2,"targets":[{"POSITION":0}]}]}
        ],
        "nodes":[{"mesh":0},{"mesh":1,"translation":[10,0,0]},{"mesh":0,"scale":[-1,1,1]}]
    }"#;

    fn shared_scene(indices: &[u8]) -> Result<Scene> {
        let mut bytes = Vec::new();
        for v in [[1f32, 0., 0.], [0., 1., 0.], [0., 0., 1.], [1., 1., 1.]] {
            bytes.extend_from_slice(bytemuck::bytes_of(&v));
        }
        bytes.extend_from_slice(indices);
        let mut resources = Resources::default();
        resources.documents.insert("mesh.bin", &bytes);
        let mut scene = Scene::default();
        decode(8, SHARED, resources, None, &mut scene)?;
        Ok(scene)
    }

    #[test]
    fn remap_only_reuses_vertices_within_the_current_mesh() {
        let scene = shared_scene(&[3, 1, 2, 0, 2, 1]).unwrap();
        let positions = scene
            .vertices
            .iter()
            .map(|v| v.position)
            .collect::<Vec<_>>();
        assert_eq!(
            positions,
            [
                [1., 1., 1.],
                [0., 1., 0.],
                [0., 0., 1.],
                [11., 0., 0.],
                [10., 0., 1.],
                [10., 1., 0.],
                [-1., 1., 1.],
                [0., 1., 0.],
                [0., 0., 1.],
            ]
        );
        let ids = scene
            .rig
            .offsets
            .iter()
            .map(|v| v.index)
            .collect::<Vec<_>>();
        assert_eq!(ids, [1, 2, 0, 3, 5, 4, 7, 8, 6]);
        assert_eq!(scene.rig.ends, [3, 6, 9]);
        assert_eq!(scene.rig.offsets[3].position, [1., 0., 0.]);
        assert_eq!(scene.rig.offsets[8].position, [-1., 1., 1.]);
    }

    #[test]
    fn invalid_shared_indices_and_short_buffers_are_rejected() {
        assert!(shared_scene(&[3, 1, 2, 0, 2, 4]).is_err());
        assert!(shared_scene(&[3, 1, 2, 0, 2]).is_err());
    }
}
