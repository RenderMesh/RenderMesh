use super::{Group, Node, Part};
use crate::formats::{scene::Scene, surface};
use crate::schema::{Error, Result};
use glam::Mat4;
use std::collections::{HashMap, HashSet};

#[derive(Clone, Copy)]
enum Value {
    Scalar(u32),
    Vector([u32; 3]),
    Function(i32),
}

impl Value {
    fn scalar(self) -> Result<u32> {
        match self {
            Self::Scalar(x) => Ok(x),
            _ => Err(Error::Input),
        }
    }
    fn vector(self) -> Result<[u32; 3]> {
        match self {
            Self::Vector(v) => Ok(v),
            _ => Err(Error::Input),
        }
    }
}

type Inputs<'a> = HashMap<&'a str, Value>;

#[derive(Default)]
struct Compiler {
    slots: HashMap<[u32; 5], u32>,
    code: Vec<[u32; 5]>,
    active: HashSet<i32>,
    visits: usize,
}

const OPS: [&str; 32] = [
    "constant",
    "addition",
    "subtraction",
    "multiplication",
    "division",
    "min",
    "max",
    "abs",
    "sqrt",
    "sin",
    "cos",
    "tan",
    "asin",
    "acos",
    "atan",
    "atan2",
    "fmod",
    "pow",
    "exp",
    "log",
    "log2",
    "log10",
    "cosh",
    "sinh",
    "tanh",
    "round",
    "ceil",
    "floor",
    "sign",
    "fract",
    "mod",
    "select",
];

impl Compiler {
    fn emit(&mut self, instruction: [u32; 5]) -> Result<u32> {
        if let Some(&id) = self.slots.get(&instruction) {
            return Ok(id);
        }
        if self.code.len() >= 4096 {
            return Err(Error::Capacity);
        }
        let id = self.code.len() as u32 + 3;
        self.code.push(instruction);
        self.slots.insert(instruction, id);
        Ok(id)
    }

    fn binary(&mut self, op: u32, a: u32, b: u32) -> Result<u32> {
        self.emit([op, a, b, 0, 0])
    }
    fn constant(&mut self, v: f32) -> Result<u32> {
        self.binary(0, v.to_bits(), 0)
    }

    fn position(&mut self, m: Mat4) -> Result<Value> {
        let mut slots = [0; 3];
        for (axis, slot) in slots.iter_mut().enumerate() {
            let mut sum = None;
            for (i, c) in m.row(axis).to_array().into_iter().enumerate() {
                if c == 0. {
                    continue;
                }
                let term = if i == 3 {
                    self.constant(c)?
                } else if c == 1. {
                    i as u32
                } else {
                    let factor = self.constant(c)?;
                    self.binary(3, i as u32, factor)?
                };
                sum = Some(if let Some(id) = sum {
                    self.binary(1, id, term)?
                } else {
                    term
                });
            }
            *slot = if let Some(id) = sum {
                id
            } else {
                self.constant(0.)?
            };
        }
        Ok(Value::Vector(slots))
    }

    fn call(&mut self, part: &Part, id: i32, channel: &str, args: &Inputs<'_>) -> Result<Value> {
        if self.active.len() >= 64 || !self.active.insert(id) {
            return Err(Error::Input);
        }
        let function = part.functions.get(&id).ok_or(Error::Input)?;
        let mut nodes = HashMap::new();
        for node in &function.children {
            if !node.attr("identifier").is_empty() {
                nodes.insert(node.attr("identifier"), node);
            }
        }
        let output = function
            .required("out")?
            .children
            .iter()
            .find(|n| n.attr("identifier") == channel)
            .ok_or(Error::Input)?
            .attr("ref");
        let mut values = HashMap::new();
        let mut pending = vec![(output, false)];
        let mut visiting = HashSet::new();
        while let Some((reference, expanded)) = pending.pop() {
            if values.contains_key(reference) {
                continue;
            }
            let (name, slot) = reference.split_once('.').unwrap_or((reference, reference));
            if name == "inputs" {
                values.insert(reference, *args.get(slot).ok_or(Error::Input)?);
                continue;
            }
            let node = *nodes.get(name).ok_or(Error::Input)?;
            let inputs = node.child("in").map_or(&[][..], |n| n.children.as_slice());
            if !expanded {
                self.visits += 1;
                if self.visits > 16384 || visiting.len() >= 128 || !visiting.insert(reference) {
                    return Err(Error::Input);
                }
                pending.push((reference, true));
                for input in inputs.iter().rev() {
                    pending.push((input.attr("ref"), false));
                }
            } else {
                let mut params = HashMap::new();
                for input in inputs {
                    params.insert(
                        input.attr("identifier"),
                        *values.get(input.attr("ref")).ok_or(Error::Input)?,
                    );
                }
                let value = self.eval(part, node, slot, &params)?;
                visiting.remove(reference);
                values.insert(reference, value);
            }
        }
        self.active.remove(&id);
        values.get(output).copied().ok_or(Error::Input)
    }

    fn math(&mut self, op: u32, args: &[Value]) -> Result<Value> {
        let vector = args.iter().any(|a| matches!(a, Value::Vector(_)));
        let mut row = [op, 0, 0, 0, 0];
        let mut result = [0; 3];
        for (axis, slot) in result.iter_mut().enumerate() {
            for (i, value) in args.iter().enumerate() {
                row[i + 1] = match value {
                    Value::Scalar(x) => *x,
                    Value::Vector(v) => v[axis],
                    _ => return Err(Error::Input),
                };
            }
            *slot = self.emit(row)?;
            if !vector {
                return Ok(Value::Scalar(*slot));
            }
        }
        Ok(Value::Vector(result))
    }

    fn eval(&mut self, part: &Part, node: &Node, slot: &str, params: &Inputs<'_>) -> Result<Value> {
        use Value::*;
        let arg = |key: &str| params.get(key).copied().ok_or(Error::Input);
        Ok(match &*node.tag {
            "constant" => Scalar(self.constant(node.float("value", 0.)?)?),
            "constvec" => Vector([
                self.constant(node.float("x", 0.)?)?,
                self.constant(node.float("y", 0.)?)?,
                self.constant(node.float("z", 0.)?)?,
            ]),
            "constresourceid" => Function(node.id("value")?),
            "functioncall" => {
                let Function(id) = arg("functionID")? else {
                    return Err(Error::Input);
                };
                self.call(part, id, slot, params)?
            }
            "composevector" => Vector([
                arg("x")?.scalar()?,
                arg("y")?.scalar()?,
                arg("z")?.scalar()?,
            ]),
            "vectorfromscalar" => Vector([arg("A")?.scalar()?; 3]),
            "decomposevector" => Scalar(
                arg("A")?.vector()?[match slot {
                    "x" => 0,
                    "y" => 1,
                    "z" => 2,
                    _ => return Err(Error::Input),
                }],
            ),
            "dot" | "length" => {
                let a = arg("A")?.vector()?;
                let length = &*node.tag == "length";
                let b = if length { a } else { arg("B")?.vector()? };
                let mut sum = self.binary(3, a[0], b[0])?;
                for i in 1..3 {
                    let v = self.binary(3, a[i], b[i])?;
                    sum = self.binary(1, sum, v)?;
                }
                Scalar(if length { self.binary(8, sum, 0)? } else { sum })
            }
            "cross" => {
                let (a, b) = (arg("A")?.vector()?, arg("B")?.vector()?);
                let mut result = [0; 3];
                for (i, value) in result.iter_mut().enumerate() {
                    let (j, k) = ((i + 1) % 3, (i + 2) % 3);
                    let left = self.binary(3, a[j], b[k])?;
                    let right = self.binary(3, a[k], b[j])?;
                    *value = self.binary(2, left, right)?;
                }
                Vector(result)
            }
            "clamp" => {
                let upper = self.math(5, &[arg("A")?, arg("max")?])?;
                self.math(6, &[arg("min")?, upper])?
            }
            kind => {
                let op = OPS
                    .iter()
                    .position(|&name| name == kind)
                    .ok_or(Error::Unsupported)? as u32;
                match op {
                    1..=6 | 15..=17 | 30 => self.math(op, &[arg("A")?, arg("B")?])?,
                    31 => self.math(op, &[arg("A")?, arg("B")?, arg("C")?, arg("D")?])?,
                    _ => self.math(op, &[arg("A")?])?,
                }
            }
        })
    }
}

pub(super) fn draw(
    scene: &mut Scene,
    part: &Part,
    obj: &Node,
    level: &Node,
    world: Mat4,
) -> Result<()> {
    let domain = part.objects.get(&level.id("meshid")?).ok_or(Error::Input)?;
    let group = part.groups.get(&obj.int("pid", domain.int("pid", -1)?)?);
    let index = obj.int("pindex", domain.int("pindex", 0)?)?;
    let color = Group::color(group, index, u32::MAX)?;
    let material = Group::material(group, index)?;
    let bbox = matches!(level.attr("meshbboxonly"), "true" | "1");
    let feature = level.float("minfeaturesize", 0.)?;
    let fallback = level.float("fallbackvalue", 0.)?;
    let mut program = Compiler::default();
    let pos = program.position(level.transform()?)?;
    let channel = level.attr("channel");
    let channel = channel.split_once(':').map_or(channel, |(_, key)| key);
    let slot = program
        .call(
            part,
            level.id("functionid")?,
            channel,
            &HashMap::from([("pos", pos)]),
        )?
        .scalar()?;
    let region = domain.required("mesh")?.domain(bbox)?;
    let settings = [
        slot,
        u32::from(bbox),
        color,
        feature.to_bits(),
        fallback.to_bits(),
    ];
    surface::draw(scene, world, |writer| {
        surface::level_set::generate(writer, &program.code, &region, settings)
    })?;
    let name = [obj.attr("name"), domain.attr("name"), obj.attr("id")]
        .into_iter()
        .find(|s| !s.is_empty())
        .ok_or(Error::Input)?;
    scene.end(material, name, "")
}
