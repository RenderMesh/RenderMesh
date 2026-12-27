use super::{Group, Node, Part};
use crate::formats::{scene::Scene, surface};
use crate::schema::{Error, Result};
use glam::{Mat4, Vec3};
use std::collections::HashMap;
use std::f64::consts::PI;

#[derive(Default)]
struct Batch {
    material: u32,
    radius: f32,
    beams: Vec<[u32; 12]>,
}

#[derive(Clone, Copy, Default)]
struct Ball {
    batch: usize,
    radius: f32,
    color: u32,
}

fn cap(text: &str, default: u32) -> Result<u32> {
    match text {
        "" => Ok(default),
        "butt" => Ok(0),
        "hemisphere" => Ok(1),
        "sphere" => Ok(2),
        _ => Err(Error::Input),
    }
}

fn endpoint(p: Vec3, r: f32, color: u32, cap: u32) -> [u32; 6] {
    [
        p.x.to_bits(),
        p.y.to_bits(),
        p.z.to_bits(),
        r.to_bits(),
        color,
        cap,
    ]
}

fn pair(a: [u32; 6], b: [u32; 6]) -> [u32; 12] {
    let mut pair = [0; 12];
    pair[..6].copy_from_slice(&a);
    pair[6..].copy_from_slice(&b);
    pair
}

fn collect(part: &Part, obj: &Node, lattice: &Node, vertices: &[Vec3]) -> Result<Vec<Batch>> {
    let mut batches = Vec::new();
    let mut by_material = HashMap::new();
    let radius = lattice.float("radius", 0.)?;
    let minimum = lattice.float("minlength", 0.)?;
    if minimum < 0. {
        return Err(Error::Input);
    }
    let end = cap(lattice.attr("cap"), 2)?;
    let pid = lattice.int("pid", obj.int("pid", -1)?)?;
    let property = lattice.int("pindex", obj.int("pindex", 0)?)?;
    let mode = lattice.attr("ballmode");
    let default_ball = lattice.float("ballradius", 0.)?;
    let mut overrides = HashMap::new();
    if let Some(balls) = lattice.child("balls") {
        for ball in balls.all("ball") {
            overrides.insert(ball.id("vindex")? as usize, ball.float("r", default_ball)?);
        }
    }
    let mut balls = vec![Ball::default(); vertices.len()];
    for beam in lattice.required("beams")?.all("beam") {
        let a = beam.id("v1")? as usize;
        let b = beam.id("v2")? as usize;
        let delta = *vertices.get(a).ok_or(Error::Input)? - *vertices.get(b).ok_or(Error::Input)?;
        let length = (delta.x * delta.x + (delta.y * delta.y + delta.z * delta.z)).sqrt();
        if length < minimum || length == 0. {
            continue;
        }
        let group = part.groups.get(&beam.int("pid", pid)?);
        let first = beam.int("p1", property)?;
        let material = Group::material(group, first)?;
        let index = *by_material.entry(material).or_insert_with(|| {
            let index = batches.len();
            batches.push(Batch {
                material,
                ..Batch::default()
            });
            index
        });
        let batch = &mut batches[index];
        let mut put = |i: usize, r: f32, p: i32, style: u32| -> Result<[u32; 6]> {
            if r <= 0. {
                return Err(Error::Input);
            }
            batch.radius = batch.radius.max(r);
            let color = Group::color(group, p, u32::MAX)?;
            let ball = match mode {
                "all" => overrides.get(&i).copied().unwrap_or(default_ball),
                "mixed" => overrides.get(&i).copied().unwrap_or(0.),
                _ => 0.,
            };
            let size = if style == 2 { r.max(ball) } else { ball };
            if size > balls[i].radius {
                balls[i] = Ball {
                    batch: index,
                    radius: size,
                    color,
                };
            }
            Ok(endpoint(vertices[i], r, color, style))
        };
        let r = beam.float("r1", radius)?;
        let start = put(a, r, first, cap(beam.attr("cap1"), end)?)?;
        let stop = put(
            b,
            beam.float("r2", r)?,
            beam.int("p2", first)?,
            cap(beam.attr("cap2"), end)?,
        )?;
        batch.beams.push(pair(start, stop));
    }
    for (i, ball) in balls.into_iter().enumerate() {
        if ball.radius <= 0. {
            continue;
        }
        let batch = &mut batches[ball.batch];
        let p = endpoint(vertices[i], ball.radius, ball.color, 3);
        batch.radius = batch.radius.max(ball.radius);
        batch.beams.push(pair(p, p));
    }
    Ok(batches)
}

pub(super) fn draw(
    scene: &mut Scene,
    part: &Part,
    obj: &Node,
    mesh: &Node,
    lattice: &Node,
    world: Mat4,
    name: &str,
) -> Result<()> {
    let vertices = mesh.vertices()?;
    let mode = match match lattice.attr("clippingmode") {
        "" => lattice.attr("clipping"),
        s => s,
    } {
        "" | "none" => 0,
        "inside" => 1,
        "outside" => 2,
        _ => return Err(Error::Input),
    };
    let clip = if mode == 0 {
        Vec::new()
    } else {
        part.objects
            .get(&lattice.id("clippingmesh")?)
            .ok_or(Error::Input)?
            .required("mesh")?
            .domain(false)?
    };
    let low = vertices
        .iter()
        .copied()
        .fold(Vec3::splat(f32::INFINITY), Vec3::min);
    let high = vertices
        .iter()
        .copied()
        .fold(Vec3::splat(f32::NEG_INFINITY), Vec3::max);
    let delta = high - low;
    let tolerance = (delta.x * delta.x + (delta.y * delta.y + delta.z * delta.z)).sqrt() * 0.0002;
    for batch in collect(part, obj, lattice, vertices)? {
        let angle = (1. - f64::from((tolerance / batch.radius).clamp(0., 1.))).acos();
        let sides = 4 * ((PI / (4. * angle)).ceil() as u32).clamp(3, 12);
        surface::draw(scene, world, |writer| {
            surface::lattice::generate(writer, &batch.beams, &clip, sides, mode)
        })?;
        scene.end(batch.material, name, "")?;
    }
    Ok(())
}
