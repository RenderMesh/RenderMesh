mod animations;
mod textures;

use crate::formats::cuboid::{
    self, Boxes, UNIT, Uv, array, flag, number,
    transform::{around, pivot, point, translate, zyx},
    vec3, vector,
};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec2, Vec3};
use std::collections::HashMap;
use textures::Textures;

struct Model<'a> {
    elements: HashMap<&'a str, &'a Value>,
    groups: HashMap<&'a str, &'a Value>,
    indices: HashMap<&'a str, i32>,
    angles: Vec<Vec3>,
    textures: Textures<'a>,
    boxes: Boxes,
}

pub(crate) fn decode(input: &[u8], scene: &mut Scene) -> Result<()> {
    let root = parse(input)?;
    cuboid::display(scene, &root)?;
    let elements = root.list("elements")?;
    let mut model = Model {
        elements: by_id(elements),
        groups: by_id(root.list("groups")?),
        indices: HashMap::new(),
        angles: Vec::new(),
        textures: Textures::new(&root, scene)?,
        boxes: Boxes::default(),
    };
    let base = Mat4::from_scale(Vec3::splat(UNIT));
    let tree = root.list("outliner")?;
    if tree.is_empty() {
        for el in elements {
            model.element(el, scene, base, -1)?
        }
    } else {
        model.visit(tree, scene, base, -1, 0)?;
    }
    model.boxes.finish(scene)?;
    animations::read(&root, scene, &model.indices, &model.angles)
}

fn by_id(elements: &[Value]) -> HashMap<&str, &Value> {
    elements
        .iter()
        .filter_map(|v| Some((v.text("uuid")?, v)))
        .collect()
}

fn visible(value: &Value) -> bool {
    flag(value, "visibility", true) && flag(value, "export", true)
}

impl<'a> Model<'a> {
    fn visit(
        &mut self,
        nodes: &'a [Value],
        scene: &mut Scene,
        parent: Mat4,
        joint: i32,
        depth: usize,
    ) -> Result<()> {
        if depth >= 256 {
            return Err(Error::Input);
        }
        for node in nodes {
            if let Some(id) = node.as_str() {
                if let Some(&el) = self.elements.get(id) {
                    self.element(el, scene, parent, joint)?;
                }
                continue;
            }
            if !node.is_object() {
                return Err(Error::Input);
            }
            let group = node
                .text("uuid")
                .and_then(|id| self.groups.get(id))
                .copied()
                .unwrap_or(node);
            if !visible(group) {
                continue;
            }
            let origin = vector(group, "origin")?;
            let rotation = vector(group, "rotation")?;
            let transform = around(parent, origin, rotation);
            let uuid = group.text("uuid");
            let fallback;
            let name = if let Some(n) = group.text("name").or(uuid) {
                n
            } else {
                fallback = format!("group_{}", self.angles.len());
                &fallback
            };
            let id = cuboid::bone(scene, name, joint, pivot(transform, origin))?;
            if let Some(key) = uuid
                && self.indices.insert(key, id).is_some()
            {
                return Err(Error::Input);
            }
            self.angles.push(rotation);
            self.visit(node.list("children")?, scene, transform, id, depth + 1)?;
        }
        Ok(())
    }

    fn element(&mut self, el: &Value, scene: &mut Scene, parent: Mat4, joint: i32) -> Result<()> {
        if !visible(el) {
            return Ok(());
        }
        let origin = vector(el, "origin")?;
        let rotation = vector(el, "rotation")?;
        let transform = around(parent, origin, rotation);
        match el.text("type").unwrap_or("cube") {
            "cube" => self.cube(el, scene, transform, joint),
            "mesh" => self.polygons(el, scene, translate(transform, origin), joint),
            "locator" => {
                let pos = el.get("position").map_or(Ok(origin), vec3)?;
                cuboid::locator(
                    scene,
                    el.text("name").unwrap_or_default(),
                    joint,
                    zyx(pivot(parent, pos), rotation),
                )
            }
            _ => Ok(()),
        }
    }

    fn cube(&mut self, el: &Value, scene: &mut Scene, transform: Mat4, joint: i32) -> Result<()> {
        let from = vector(el, "from")?;
        let to = vector(el, "to")?;
        let inflate = Vec3::splat(number(el, "inflate", 0.));
        let faces = el.get("faces");
        let start = Vec2::from_array(el.get("uv_offset").map_or(Ok([0.; 2]), array)?);
        let box_uv = flag(el, "box_uv", false);
        let mirror = flag(el, "mirror_uv", false);
        let extent = self.textures.extent;
        self.boxes.push(
            scene,
            transform,
            from - inflate,
            to + inflate,
            joint,
            |side, scene| {
                let face = faces.and_then(|list| list.get(side.key()));
                if faces.is_some()
                    && face.is_none_or(|f| {
                        !flag(f, "enabled", true) || f.get("texture").is_some_and(|t| t.is_null())
                    })
                {
                    return Ok(None);
                }
                let material = self.textures.material(scene, face)?;
                if !box_uv
                    && let Some(face) = face
                    && let Some(uv) = face.get("uv")
                {
                    let [u, v, s, t] = array(uv)?;
                    return Ok(Some(Uv {
                        material,
                        rect: [u / extent.x, v / extent.y, s / extent.x, t / extent.y],
                        rotation: number(face, "rotation", 0.) as i32,
                    }));
                }
                Ok(Some(Uv::atlas(
                    material,
                    side,
                    start,
                    to - from,
                    extent,
                    mirror,
                )))
            },
        )
    }

    fn polygons(
        &mut self,
        el: &Value,
        scene: &mut Scene,
        transform: Mat4,
        joint: i32,
    ) -> Result<()> {
        let positions = el.required("vertices")?;
        let mut ids = Vec::new();
        for (_, face) in el.required("faces")?.as_object().ok_or(Error::Input)? {
            let vertices = face.list("vertices")?;
            if vertices.len() < 3 || face.get("texture").is_some_and(|t| t.is_null()) {
                continue;
            }
            ids.clear();
            let coords = face.get("uv");
            for v in vertices {
                let key = v.as_str().ok_or(Error::Input)?;
                let p = point(transform, vec3(positions.required(key)?)?);
                let uv = coords.and_then(|v| v.get(key)).map_or(Ok([0.; 2]), array)?;
                ids.push(cuboid::vertex(
                    scene,
                    p,
                    Vec2::from_array(uv) / self.textures.extent,
                    [0; 4],
                    joint,
                )?);
            }
            scene.face(&ids)?;
            let m = self.textures.material(scene, Some(face))?;
            scene.end(m, "", "")?;
        }
        Ok(())
    }
}
