mod archive;
mod field;
mod lattice;
mod layers;
mod materials;
mod xml;

use crate::formats::scene::{Scene, Topology};
use crate::schema::{Error, Result, Vertex};
use archive::Archive;
use glam::{Mat3, Mat4, Vec3, Vec4};
use materials::Group;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use xml::{INHERIT, Node};

struct Part {
    path: String,
    scale: f32,
    build: Option<Node>,
    objects: HashMap<i32, Node>,
    functions: HashMap<i32, Node>,
    groups: HashMap<i32, Group>,
    corners: bool,
}

impl Part {
    fn read(path: String, archive: &mut Archive<'_>, scene: &mut Scene) -> Result<Self> {
        let mut root = archive.document(&path, scene)?;
        if &*root.tag != "model" {
            return Err(Error::Input);
        }
        let scale = match root.attr("unit") {
            "micron" => 1e-6,
            "" | "millimeter" => 0.001,
            "centimeter" => 0.01,
            "meter" => 1.,
            "inch" => 0.0254,
            "foot" => 0.3048,
            _ => return Err(Error::Input),
        };
        let mut resources = None;
        let mut build = None;
        for node in root.children.drain(..) {
            match &*node.tag {
                "resources" => resources = Some(node),
                "build" => build = Some(node),
                _ => {}
            }
        }
        let resources = resources.ok_or(Error::Input)?;
        let groups = materials::read(&resources, archive, &path, scene)?;
        let corners = groups
            .values()
            .any(|g| g.colors.is_some() || g.uv.is_some());
        let mut objects = HashMap::new();
        let mut functions = HashMap::new();
        for node in resources.children {
            let map = match &*node.tag {
                "object" => &mut objects,
                "implicitfunction" => &mut functions,
                _ => continue,
            };
            if map.insert(node.id("id")?, node).is_some() {
                return Err(Error::Input);
            }
        }
        Ok(Self {
            path,
            scale,
            build,
            objects,
            functions,
            groups,
            corners,
        })
    }
}

fn point(matrix: Mat4, p: Vec3) -> Vec3 {
    (matrix.x_axis * p.x + (matrix.y_axis * p.y + (matrix.z_axis * p.z + matrix.w_axis))).truncate()
}

fn transform(parent: Mat4, local: Mat4) -> Mat4 {
    let column = |v: Vec4| parent.x_axis * v.x + (parent.y_axis * v.y + parent.z_axis * v.z);
    Mat4::from_cols(
        column(local.x_axis),
        column(local.y_axis),
        column(local.z_axis),
        point(parent, local.w_axis.truncate()).extend(1.),
    )
}

fn vertex(p: Vec3, color: u32, uv: [f32; 2]) -> Vertex {
    Vertex {
        position: p.to_array(),
        color,
        uv,
        normal: [0; 4],
    }
}

fn triangles(
    scene: &mut Scene,
    part: &Part,
    obj: &Node,
    surface: &Node,
    world: Mat4,
    name: &str,
) -> Result<()> {
    let source = surface.vertices()?;
    let base = scene.vertices.len() as u32;
    let reverse = Mat3::from_mat4(world).determinant() < 0.;
    scene.reserve(source.len())?;
    if !part.corners {
        for &p in source {
            scene.push(vertex(point(world, p), u32::MAX, [0.; 2]))?;
        }
    }
    let mut corners = HashMap::new();
    let pid = obj.int("pid", -1)?;
    let default = obj.int("pindex", 0)?;
    let mut active = 0;
    for face in surface.faces() {
        let group = part.groups.get(&if face.group == INHERIT {
            pid
        } else {
            face.group
        });
        let p = face.properties;
        let first = if p[0] == INHERIT { default } else { p[0] };
        let material = Group::material(group, first)?;
        if material != active {
            scene.end(active, name, "")?;
            active = material;
        }
        let mut indices = face.vertices;
        for (i, index) in indices.iter_mut().enumerate() {
            let position = source.get(*index as usize).ok_or(Error::Input)?;
            if !part.corners {
                *index += base;
                continue;
            }
            let property = if p[i] == INHERIT { first } else { p[i] };
            if property < 0 {
                return Err(Error::Input);
            }
            let color = Group::color(group, property, u32::MAX)?;
            let [u, v] = Group::uv(group, property)?.unwrap_or_default();
            let key = [*index, color, u.to_bits(), v.to_bits()];
            *index = match corners.entry(key) {
                std::collections::hash_map::Entry::Occupied(e) => *e.get(),
                std::collections::hash_map::Entry::Vacant(e) => {
                    *e.insert(scene.push(vertex(point(world, *position), color, [u, v]))?)
                }
            };
        }
        if reverse {
            indices.swap(0, 1);
        }
        scene.indexed(Topology::Triangles, &indices)?;
    }
    scene.end(active, name, "")
}

struct Assembly<'a> {
    archive: Archive<'a>,
    parts: HashMap<String, Rc<Part>>,
    visiting: HashSet<(*const Part, i32)>,
    remaining: usize,
}

impl Assembly<'_> {
    fn part(&mut self, path: String, scene: &mut Scene) -> Result<Rc<Part>> {
        if let Some(part) = self.parts.get(&path) {
            return Ok(part.clone());
        }
        let part = Rc::new(Part::read(path.clone(), &mut self.archive, scene)?);
        self.parts.insert(path, part.clone());
        Ok(part)
    }

    fn build(
        &mut self,
        scene: &mut Scene,
        owner: &Rc<Part>,
        item: &Node,
        parent: Mat4,
    ) -> Result<()> {
        self.remaining = self.remaining.checked_sub(1).ok_or(Error::Capacity)?;
        let path = item.attr("path");
        let target = if path.is_empty() {
            owner.clone()
        } else {
            self.part(self.archive.resolve(&owner.path, path)?, scene)?
        };
        let id = item.id("objectid")?;
        let key = (Rc::as_ptr(&target), id);
        if self.visiting.len() >= 256 || !self.visiting.insert(key) {
            return Err(Error::Input);
        }
        let obj = target.objects.get(&id).ok_or(Error::Input)?;
        let mut world = if item.attr("transform").is_empty() {
            parent
        } else {
            transform(parent, item.transform()?)
        };
        if target.scale != owner.scale {
            let factor = target.scale / owner.scale;
            world.x_axis *= factor;
            world.y_axis *= factor;
            world.z_axis *= factor;
        }
        if !world.is_finite() {
            return Err(Error::Input);
        }
        let name = match obj.attr("name") {
            "" => obj.attr("id"),
            s => s,
        };
        if let Some(mesh) = obj.child("mesh") {
            if !mesh.faces().is_empty() {
                triangles(scene, &target, obj, mesh, world, name)?;
            }
            if let Some(lattice) = mesh.child("beamlattice") {
                lattice::draw(scene, &target, obj, mesh, lattice, world, name)?;
            }
        }
        if let Some(level) = obj.child("levelset") {
            field::draw(scene, &target, obj, level, world)?;
        }
        if let Some(parts) = obj.child("components") {
            for child in parts.all("component") {
                self.build(scene, &target, child, world)?;
            }
        }
        self.visiting.remove(&key);
        Ok(())
    }
}

pub fn decode(data: &[u8], scene: &mut Scene) -> Result<()> {
    let mut archive = Archive::open(data)?;
    let path = archive.root(scene)?;
    let mut assembly = Assembly {
        archive,
        parts: HashMap::new(),
        visiting: HashSet::new(),
        remaining: 1 << 20,
    };
    scene.material(u32::MAX, false);
    let part = assembly.part(path, scene)?;
    let base = Mat4::from_cols(
        Vec4::X * part.scale,
        Vec4::NEG_Z * part.scale,
        Vec4::Y * part.scale,
        Vec4::W,
    );
    for item in part.build.as_ref().ok_or(Error::Input)?.all("item") {
        assembly.build(scene, &part, item, base)?;
    }
    Ok(())
}
