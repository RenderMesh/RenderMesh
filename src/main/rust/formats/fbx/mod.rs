mod ascii;
mod binary;
mod curve;
mod geometry;
mod materials;
mod motion;
mod node;
mod nurbs;
mod recover;
mod rig;
mod shapes;

use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use materials::Materials;
use motion::Motion;
use node::Node;
use rig::Skeleton;
use std::collections::HashMap;

#[derive(Clone, Copy)]
struct Link<'a> {
    from: i64,
    to: i64,
    channel: &'a str,
    kind: &'a str,
}

struct Graph<'a> {
    objects: HashMap<i64, &'a Node>,
    order: Vec<i64>,
    links: Vec<Link<'a>>,
    children: HashMap<i64, Vec<Link<'a>>>,
    parents: HashMap<i64, Vec<i64>>,
}

impl<'a> Graph<'a> {
    fn new(root: &'a Node) -> Result<Self> {
        let mut objects = HashMap::new();
        let mut order = Vec::new();
        for obj in &root.require("Objects")?.children {
            if let Ok(id) = obj.id(0)
                && objects.insert(id, obj).is_none()
            {
                order.push(id);
            }
        }
        let mut graph = Self {
            objects,
            order,
            links: Vec::new(),
            children: HashMap::new(),
            parents: HashMap::new(),
        };
        if let Some(nodes) = root.get("Connections") {
            for node in nodes.children.iter().filter(|v| v.name == "C") {
                let link = Link {
                    from: node.id(1)?,
                    to: node.id(2)?,
                    channel: node.text(3),
                    kind: node.text(0),
                };
                graph.links.push(link);
                graph.children.entry(link.to).or_default().push(link);
                if link.kind == "OO" {
                    graph.parents.entry(link.from).or_default().push(link.to);
                }
            }
        }
        Ok(graph)
    }
    fn nodes(&self) -> impl Iterator<Item = (i64, &'a Node)> {
        self.order.iter().map(|id| (*id, self.objects[id]))
    }
    fn edges(&self, id: i64) -> impl Iterator<Item = &Link<'a>> {
        self.children.get(&id).into_iter().flatten()
    }
    fn children(&self, id: i64) -> impl Iterator<Item = (i64, &'a Node)> {
        self.edges(id)
            .filter_map(|link| Some((link.from, *self.objects.get(&link.from)?)))
    }
    fn parents(&self, id: i64) -> impl Iterator<Item = (i64, &'a Node)> {
        self.parents
            .get(&id)
            .into_iter()
            .flatten()
            .filter_map(|id| Some((*id, *self.objects.get(id)?)))
    }
    fn models(&self, id: i64) -> impl Iterator<Item = i64> {
        self.parents(id)
            .filter(|(_, v)| v.name == "Model")
            .map(|(id, _)| id)
    }
}

pub(crate) fn decode(data: &[u8], scene: &mut Scene) -> Result<()> {
    if data.len() < 27 {
        return Err(Error::Input);
    }
    let root = if data.starts_with(b"Kaydara FBX Binary  \0\x1a\0") {
        binary::read(data, false, scene)?
    } else if data.starts_with(b"Kaydara FBX Binary   \x1a ") {
        binary::read(data, true, scene)?
    } else {
        ascii::read(data)?
    };
    let graph = Graph::new(&root)?;
    let mut motion = Motion::new(&graph, root.get("FBXHeaderExtension"))?;
    let skeleton = Skeleton::new(&graph, root.get("GlobalSettings"), &motion.models, scene)?;
    let mut materials = Materials::new(scene);
    for (id, node) in graph.nodes().filter(|(_, n)| n.name == "Geometry") {
        let mesh = match node.text(2) {
            "Mesh"
                if node.get("Vertices").is_some() && node.get("PolygonVertexIndex").is_some() =>
            {
                Some(geometry::Mesh::new(node)?)
            }
            "Mesh" => {
                scene.report(1, &format!("Missing FBX mesh data for geometry {id}"))?;
                continue;
            }
            "NurbsCurve" => None,
            _ => continue,
        };
        let mut emit = |model: Option<i64>| -> Result<()> {
            let world = skeleton.world(model);
            let transform = if let Some(id) = model {
                crate::animation::compose(world, rig::geometric(graph.objects[&id])?)
            } else {
                world
            };
            let palette = materials.palette(&graph, model, scene)?;
            let name = model.map_or(node, |id| graph.objects[&id]).label();
            let rigid = skeleton.closest(model);
            if let Some(mesh) = &mesh {
                let skin = skeleton.skin(&graph, id, world, mesh.points(), scene)?;
                let mut shapes = shapes::Shapes::new(&graph, id, mesh.points(), scene)?;
                let transform = crate::formats::transform::Transform::new(transform, false);
                mesh.emit(
                    scene,
                    geometry::Instance {
                        transform,
                        palette: &palette,
                        name,
                        skin,
                        rigid,
                    },
                    &mut shapes,
                )?;
                shapes.emit(scene, &mut motion, transform)?;
            } else {
                nurbs::emit(node, scene, transform, rigid)?;
                scene.end(palette.first().copied().unwrap_or(0), name, "")?;
            }
            Ok(())
        };
        let mut models = graph.models(id).peekable();
        if models.peek().is_none() {
            emit(None)?
        }
        for model in models {
            emit(Some(model))?;
        }
    }
    if !scene.rig.weights.is_empty() {
        scene.rig.weights.resize(scene.vertices.len(), [0; 4]);
    }
    if !scene.rig.directions.is_empty() {
        scene.rig.directions.resize(scene.rig.offsets.len(), [0; 8]);
    }
    motion.emit(&graph, &skeleton, scene)
}
