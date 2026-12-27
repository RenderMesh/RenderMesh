use super::{Graph, Node};
use crate::animation::{
    pivot::{self, inherit, orient, scale, translate},
    sampling::inverse_affine,
};
use crate::formats::{
    rig::Bone,
    scene::Scene,
    weights::{Influence, combine},
};
use crate::schema::{Error, Result};
use bytemuck::Zeroable;
use glam::{Mat3, Mat4, Vec3, Vec4};
use std::collections::{HashMap, HashSet};

fn affine(parent: Mat4, local: Mat4) -> Mat4 {
    let mut result = crate::animation::compose(parent, local);
    result.x_axis.w = 0.;
    result.y_axis.w = 0.;
    result.z_axis.w = 0.;
    result
}

fn vector(node: &Node, key: &str, default: Vec3) -> Result<Vec3> {
    let Some(v) = node.property(key) else {
        return Ok(default);
    };
    Ok(Vec3::new(v.number(4)?, v.number(5)?, v.number(6)?))
}

pub(super) fn geometric(node: &Node) -> Result<Mat4> {
    let t = vector(node, "GeometricTranslation", Vec3::ZERO)?;
    let q = pivot::rotation(vector(node, "GeometricRotation", Vec3::ZERO)?, 0)?;
    Ok(scale(
        orient(Mat4::from_translation(t), q),
        vector(node, "GeometricScaling", Vec3::ONE)?,
    ))
}

fn basis(settings: Option<&Node>) -> Result<Mat4> {
    let Some(node) = settings else {
        return Ok(Mat4::IDENTITY);
    };
    let axis = |key, sign, default| -> Result<Vec3> {
        let i = node.scalar(key, default)? as usize;
        if i > 2 {
            return Err(Error::Input);
        }
        let mut v = Vec3::ZERO;
        v[i] = node.scalar(sign, 1.)?;
        Ok(v)
    };
    let right = axis("CoordAxis", "CoordAxisSign", 0.)?;
    let up = axis("UpAxis", "UpAxisSign", 1.)?;
    let units = node.scalar("UnitScaleFactor", 1.)? / 100.;
    Ok(Mat4::from_mat3(
        Mat3::from_cols(right, up, right.cross(up)).transpose() * units,
    ))
}

pub(super) struct Transform {
    pub parent: Option<i64>,
    pub kind: i32,
    pub pivot: pivot::Pivot,
    pub local: Mat4,
}

impl Transform {
    fn new(node: &Node, parent: Option<i64>) -> Result<Self> {
        let v = |key| vector(node, key, Vec3::ZERO);
        let order = node.scalar("RotationOrder", 0.)? as u32;
        let t = v("Lcl Translation")?;
        let r = v("Lcl Rotation")?;
        let s = vector(node, "Lcl Scaling", Vec3::ONE)?;
        let rp = v("RotationPivot")?;
        let sp = v("ScalingPivot")?;
        let ro = v("RotationOffset")?;
        let so = v("ScalingOffset")?;
        let pre = pivot::rotation(v("PreRotation")?, 0)?;
        let post = pivot::rotation(v("PostRotation")?, 0)?;
        let [x, y, z, w] = post.to_array();
        let post = post.conjugate() * (x * x + (y * y + (z * z + w * w))).recip();
        let mut m = translate(translate(Mat4::from_translation(t), ro), rp);
        for q in [pre, pivot::rotation(r, order)?, post] {
            m = orient(m, q);
        }
        let local = translate(
            scale(translate(translate(translate(m, -rp), so), sp), s),
            -sp,
        );
        let kind = node.scalar("InheritType", 0.)? as i32;
        let pivot = pivot::Pivot {
            translation: t.to_array(),
            rotation: r.to_array(),
            scale: s.to_array(),
            order,
            first: (ro + rp).to_array(),
            middle: (so + sp - rp).to_array(),
            last: (-sp).to_array(),
            pre: pre.to_array(),
            post: post.to_array(),
            component: u32::from(kind == 0),
            parent: [1.; 3],
            ..pivot::Pivot::zeroed()
        };
        Ok(Self {
            parent,
            kind,
            pivot,
            local,
        })
    }
}

pub(super) struct Skeleton {
    pub models: HashMap<i64, Transform>,
    worlds: HashMap<i64, Mat4>,
    basis: Mat4,
    indices: HashMap<i64, u32>,
}

impl Skeleton {
    pub fn new(
        graph: &Graph<'_>,
        settings: Option<&Node>,
        animated: &HashSet<i64>,
        scene: &mut Scene,
    ) -> Result<Self> {
        let mut models = HashMap::new();
        let mut indices = HashMap::new();
        let mut joints = Vec::new();
        for (id, node) in graph.nodes().filter(|(_, v)| v.name == "Model") {
            models.insert(id, Transform::new(node, graph.models(id).next())?);
            if animated.contains(&id)
                || matches!(node.text(2), "LimbNode" | "Root")
                || graph.parents(id).any(|(_, n)| n.text(2) == "Cluster")
            {
                if joints.len() >= 65536 {
                    return Err(Error::Capacity);
                }
                indices.insert(id, joints.len() as u32);
                joints.push(id);
            }
        }
        let mut rig = Self {
            models,
            worlds: HashMap::new(),
            indices,
            basis: basis(settings)?,
        };
        let mut path = Vec::new();
        for (id, _) in graph.nodes().filter(|(_, n)| n.name == "Model") {
            let mut next = Some(id);
            while let Some(key) = next {
                if rig.worlds.contains_key(&key) {
                    break;
                }
                if path.len() >= 256 {
                    return Err(Error::Input);
                }
                path.push(key);
                next = rig.models[&key].parent;
            }
            while let Some(key) = path.pop() {
                let mut s = Vec3::ONE;
                for ancestor in rig.scaling(key) {
                    s *= Vec3::from(rig.models[&ancestor].pivot.scale);
                }
                let model = &rig.models[&key];
                let local = inherit(model.local, s, model.kind == 0);
                let world = affine(rig.world(model.parent), local);
                if !world.is_finite() {
                    return Err(Error::Input);
                }
                rig.models.get_mut(&key).ok_or(Error::Input)?.local = local;
                rig.worlds.insert(key, world);
            }
        }
        for id in joints {
            let parent = rig.closest(rig.models[&id].parent).map_or(-1, |i| i as i32);
            let name = scene.label(graph.objects[&id].label())?;
            scene.rig.bones.push(Bone {
                name,
                parent,
                rest: rig.worlds[&id].to_cols_array(),
                ..Bone::zeroed()
            });
        }
        Ok(rig)
    }

    pub fn scaling(&self, id: i64) -> impl Iterator<Item = i64> {
        let node = &self.models[&id];
        let first = if node.kind == 1 { None } else { node.parent };
        std::iter::successors(first, |id| {
            let n = &self.models[id];
            if n.kind == 0 { n.parent } else { None }
        })
    }

    pub fn closest(&self, mut id: Option<i64>) -> Option<u32> {
        while let Some(i) = id {
            if let Some(&joint) = self.indices.get(&i) {
                return Some(joint);
            }
            id = self.models[&i].parent;
        }
        None
    }

    pub fn world(&self, model: Option<i64>) -> Mat4 {
        model.map_or(self.basis, |id| self.worlds[&id])
    }

    fn binding(&self, node: &Node, world: Mat4, joint: u32, scene: &mut Scene) -> Result<u32> {
        let matrix = |key| -> Result<Option<Mat4>> {
            let Some(data) = node.get(key) else {
                return Ok(None);
            };
            let values = data.floats()?;
            if values.len() != 16 {
                return Err(Error::Input);
            }
            if values[15] == 0. {
                return Ok(None);
            }
            let m = Mat4::from_cols_slice(&values);
            if !m.is_finite() || m.row(3) != Vec4::W {
                return Err(Error::Input);
            }
            Ok(Some(m))
        };
        let inverse = if let Some(t) = matrix("Transform")? {
            affine(t, inverse_affine(world))
        } else if let Some(t) = matrix("TransformLink")? {
            inverse_affine(affine(self.basis, t))
        } else {
            return Ok(joint);
        };
        let bone = scene.rig.bones[joint as usize];
        if affine(Mat4::from_cols_array(&bone.rest), inverse).abs_diff_eq(Mat4::IDENTITY, 1e-6) {
            return Ok(joint);
        }
        let index = scene.rig.bones.len();
        if index >= 65536 || !inverse.is_finite() {
            return Err(Error::Input);
        }
        let name = scene.label(&format!("{}.bind", scene.string(bone.name)?))?;
        scene.rig.bones.push(Bone {
            name,
            parent: joint as i32,
            bound: 1,
            rest: bone.rest,
            inverse: inverse.to_cols_array(),
            ..Bone::zeroed()
        });
        Ok(index as u32)
    }

    pub fn skin(
        &self,
        g: &Graph<'_>,
        id: i64,
        world: Mat4,
        points: usize,
        scene: &mut Scene,
    ) -> Result<Skin> {
        let mut clusters = Vec::new();
        for (skin, _) in g
            .children(id)
            .filter(|(_, v)| v.name == "Deformer" && v.text(2) == "Skin")
        {
            for (cluster, node) in g
                .children(skin)
                .filter(|(_, n)| n.name == "Deformer" && n.text(2) == "Cluster")
            {
                let Some(ids) = node.get("Indexes") else {
                    continue;
                };
                let ids = ids.ints()?;
                if ids.is_empty() {
                    continue;
                }
                let weights = node.require("Weights")?.floats()?;
                if weights.len() != ids.len() {
                    return Err(Error::Input);
                }
                let Some(&joint) = g.edges(cluster).find_map(|l| self.indices.get(&l.from)) else {
                    continue;
                };
                clusters.push((self.binding(node, world, joint, scene)?, ids, weights));
            }
        }
        if clusters.is_empty() {
            return Ok(Skin::default());
        }
        let mut offsets = vec![0usize; points + 1];
        for (_, ids, weights) in &clusters {
            for (&id, &weight) in ids.iter().zip(weights.iter()) {
                if id as usize >= points || weight < 0. || !weight.is_finite() {
                    return Err(Error::Input);
                }
                if weight > 0. {
                    offsets[id as usize] += 1
                }
            }
        }
        let mut total = 0;
        for count in &mut offsets {
            if *count > 65536 {
                return Err(Error::Capacity);
            }
            total += *count;
            *count = total;
        }
        let mut weights = vec![Influence::zeroed(); total];
        for (joint, ids, values) in clusters.into_iter().rev() {
            for (&i, &weight) in ids.iter().zip(values.iter()) {
                if weight == 0. {
                    continue;
                }
                let at = &mut offsets[i as usize];
                *at -= 1;
                weights[*at] = Influence { joint, weight };
            }
        }
        Ok(Skin { offsets, weights })
    }
}

#[derive(Default)]
pub(super) struct Skin {
    offsets: Vec<usize>,
    weights: Vec<Influence>,
}

impl Skin {
    pub fn emit(&self, scene: &mut Scene, point: usize, id: u32, rigid: Option<u32>) -> Result<()> {
        let active = if self.offsets.is_empty() {
            &[][..]
        } else {
            &self.weights[self.offsets[point]..self.offsets[point + 1]]
        };
        let rig = &mut scene.rig;
        let packed = if active.is_empty() {
            let Some(joint) = rigid else { return Ok(()) };
            rig.bounds[0] = rig.bounds[0].max(joint);
            [joint | 0xffff0000, 0, 0, 0]
        } else {
            for v in active {
                rig.bounds[0] = rig.bounds[0].max(v.joint);
            }
            combine(active, id, &mut rig.additional)?
        };
        rig.weights.resize(id as usize, [0; 4]);
        rig.weights.push(packed);
        Ok(())
    }
}
