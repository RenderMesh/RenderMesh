use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec3};
use quick_xml::{
    NsReader, XmlVersion,
    events::{BytesStart, Event},
    name::ResolveResult,
};
use std::borrow::Cow;

pub const INHERIT: i32 = i32::MIN;

pub struct Triangle {
    pub vertices: [u32; 3],
    pub group: i32,
    pub properties: [i32; 3],
}

#[derive(Default)]
pub enum Rows {
    #[default]
    Empty,
    Vertices(Vec<Vec3>),
    Triangles(Vec<Triangle>),
    Texture(Vec<[f32; 2]>),
}

#[derive(Default)]
pub struct Node {
    pub tag: Box<str>,
    attributes: Vec<(Box<str>, Box<str>)>,
    pub children: Vec<Node>,
    pub rows: Rows,
}

pub fn numbers<T: std::str::FromStr>(s: &str) -> impl Iterator<Item = Result<T>> {
    s.split(|c: char| c == ',' || c.is_ascii_whitespace())
        .filter(|s| !s.is_empty())
        .map(|s| s.parse().map_err(|_| Error::Input))
}

pub fn vector<const N: usize>(s: &str) -> Result<[f32; N]> {
    let mut values = numbers::<f32>(s);
    let mut result = [0.; N];
    for v in &mut result {
        *v = values.next().ok_or(Error::Input)??;
        if !v.is_finite() {
            return Err(Error::Input);
        }
    }
    if values.next().is_some() {
        return Err(Error::Input);
    }
    Ok(result)
}

fn float(value: &str) -> Result<f32> {
    value
        .parse::<f32>()
        .ok()
        .filter(|f| f.is_finite())
        .ok_or(Error::Input)
}

fn row<T, const N: usize>(
    e: &BytesStart<'_>,
    keys: [&str; N],
    mut values: [T; N],
    parse: impl Fn(&str) -> Result<T>,
) -> Result<[T; N]> {
    let mut raw = e.attributes_raw();
    for (key, slot) in keys.iter().zip(&mut values) {
        let Some((value, rest)) = raw
            .strip_prefix(' ')
            .and_then(|s| s.strip_prefix(*key))
            .and_then(|s| s.strip_prefix("=\""))
            .and_then(|s| s.split_once('"'))
        else {
            break;
        };
        let Ok(value) = parse(value) else { break };
        *slot = value;
        raw = rest;
    }
    if !matches!(raw, "" | " ") {
        for attr in e.attributes() {
            let attr = attr.map_err(|_| Error::Input)?;
            if let Some(i) = keys.iter().position(|&k| k == attr.key.0) {
                let value = attr
                    .normalized_value(XmlVersion::Implicit1_0)
                    .map_err(|_| Error::Input)?;
                values[i] = parse(&value)?;
            }
        }
    }
    Ok(values)
}

impl Node {
    pub fn attr(&self, name: &str) -> &str {
        self.attributes
            .iter()
            .find(|(k, _)| &**k == name)
            .map_or("", |(_, v)| v)
    }
    pub fn int(&self, name: &str, default: i32) -> Result<i32> {
        match self.attr(name) {
            "" => Ok(default),
            s => s.parse().map_err(|_| Error::Input),
        }
    }
    pub fn id(&self, name: &str) -> Result<i32> {
        self.attr(name).parse().map_err(|_| Error::Input)
    }
    pub fn float(&self, name: &str, default: f32) -> Result<f32> {
        match self.attr(name) {
            "" => Ok(default),
            s => float(s),
        }
    }
    pub fn child(&self, tag: &str) -> Option<&Node> {
        self.children.iter().find(|e| &*e.tag == tag)
    }
    pub fn required(&self, tag: &str) -> Result<&Node> {
        self.child(tag).ok_or(Error::Input)
    }
    pub fn all(&self, tag: &'static str) -> impl Iterator<Item = &Node> {
        self.children.iter().filter(move |n| &*n.tag == tag)
    }
    pub fn transform(&self) -> Result<Mat4> {
        let text = self.attr("transform");
        if text.is_empty() {
            return Ok(Mat4::IDENTITY);
        }
        let [a, b, c, d, e, f, g, h, i, x, y, z] = vector(text)?;
        Ok(Mat4::from_cols_array(&[
            a, b, c, 0., d, e, f, 0., g, h, i, 0., x, y, z, 1.,
        ]))
    }
    pub fn vertices(&self) -> Result<&[Vec3]> {
        match &self.required("vertices")?.rows {
            Rows::Vertices(v) => Ok(v),
            _ => Err(Error::Input),
        }
    }
    pub fn faces(&self) -> &[Triangle] {
        match self.child("triangles").map(|n| &n.rows) {
            Some(Rows::Triangles(v)) => v,
            _ => &[],
        }
    }
    pub fn domain(&self, bounds_only: bool) -> Result<Vec<[f32; 3]>> {
        let vertices = self.vertices()?;
        if bounds_only {
            return Ok(vertices.iter().map(|v| v.to_array()).collect());
        }
        let mut data = Vec::with_capacity(self.faces().len() * 3);
        for face in self.faces() {
            for i in face.vertices {
                data.push(vertices.get(i as usize).ok_or(Error::Input)?.to_array())
            }
        }
        Ok(data)
    }

    fn dense(&mut self, tag: &str, e: &BytesStart<'_>) -> Result<bool> {
        match (&mut self.rows, tag) {
            (Rows::Vertices(rows), "vertex") => {
                rows.push(Vec3::from_array(row(e, ["x", "y", "z"], [0.; 3], float)?));
            }
            (Rows::Triangles(rows), "triangle") => {
                let [a, b, c, group, p1, p2, p3] = row(
                    e,
                    ["v1", "v2", "v3", "pid", "p1", "p2", "p3"],
                    [INHERIT; 7],
                    |s| s.parse().map_err(|_| Error::Input),
                )?;
                if a < 0 || b < 0 || c < 0 {
                    return Err(Error::Input);
                }
                rows.push(Triangle {
                    vertices: [a as u32, b as u32, c as u32],
                    group,
                    properties: [p1, p2, p3],
                });
            }
            (Rows::Texture(rows), "tex2coord") => {
                let [u, v] = row(e, ["u", "v"], [0.; 2], float)?;
                rows.push([u, 1. - v]);
            }
            _ => return Ok(false),
        }
        Ok(true)
    }
}

struct Frame {
    node: Node,
    prefixed: Option<Box<str>>,
    repaired: bool,
    dense: bool,
}

pub fn parse(data: &[u8], path: &str, scene: &mut Scene) -> Result<Node> {
    let text = if data.starts_with(b"\xff\xfe")
        || data.starts_with(b"\xfe\xff")
        || data.starts_with(b"\0\0\xfe\xff")
    {
        crate::formats::text::source(data)?
    } else {
        Cow::Borrowed(std::str::from_utf8(data).map_err(|_| Error::Input)?)
    };
    let mut reader = NsReader::from_str(&text);
    let mut stack: Vec<Frame> = Vec::new();
    let mut root = None;
    loop {
        let event = reader.read_event().map_err(|_| Error::Input)?;
        let empty = matches!(event, Event::Empty(_));
        let frame = match event {
            Event::Start(e) | Event::Empty(e) => {
                if stack.len() >= 256 || root.is_some() {
                    return Err(Error::Input);
                }
                let (ns, local) = reader.resolver().resolve_element(e.name());
                let tag = local.into_inner();
                let mut repaired = false;
                let bound = match ns {
                    ResolveResult::Bound(uri) if e.name().prefix().is_some() => Some(uri.0),
                    ResolveResult::Unknown(prefix) => {
                        let uri = stack
                            .last()
                            .and_then(|p| p.prefixed.as_deref())
                            .ok_or(Error::Input)?;
                        scene.report(
                            0,
                            &format!(
                                "Inherited namespace {uri} for unbound prefix {prefix} in {path}"
                            ),
                        )?;
                        repaired = true;
                        None
                    }
                    _ => None,
                };
                let mut dense = false;
                if let Some(parent) = stack.last_mut() {
                    if parent.repaired || parent.dense {
                        return Err(Error::Input);
                    }
                    dense = parent.node.dense(tag, &e)?;
                    if dense && empty {
                        continue;
                    }
                }
                let mut node = Node::default();
                if !dense {
                    node.tag = tag.into();
                    node.rows = match tag {
                        "vertices" => Rows::Vertices(Vec::new()),
                        "triangles" => Rows::Triangles(Vec::new()),
                        "texture2dgroup" => Rows::Texture(Vec::new()),
                        _ => Rows::Empty,
                    };
                    for a in e.attributes() {
                        let a = a.map_err(|_| Error::Input)?;
                        if a.key.as_namespace_binding().is_some() {
                            continue;
                        }
                        let (namespace, key) = reader.resolver().resolve_attribute(a.key);
                        if matches!(namespace, ResolveResult::Unknown(_)) {
                            return Err(Error::Input);
                        }
                        let value = a
                            .normalized_value(XmlVersion::Implicit1_0)
                            .map_err(|_| Error::Input)?;
                        node.attributes
                            .push((key.into_inner().into(), value.into_owned().into()));
                    }
                }
                let frame = Frame {
                    node,
                    prefixed: bound.map(Into::into),
                    repaired,
                    dense,
                };
                if !empty {
                    stack.push(frame);
                    continue;
                }
                frame
            }
            Event::End(_) => stack.pop().ok_or(Error::Input)?,
            Event::Eof if stack.is_empty() => return root.ok_or(Error::Input),
            Event::Eof | Event::DocType(_) => return Err(Error::Input),
            Event::Text(t) if stack.is_empty() && !t.trim().is_empty() => return Err(Error::Input),
            _ => continue,
        };
        if !frame.dense {
            if let Some(parent) = stack.last_mut() {
                parent.node.children.push(frame.node)
            } else {
                root = Some(frame.node)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn model(xml: &str) -> Result<Node> {
        parse(xml.as_bytes(), "test.model", &mut Scene::default())
    }

    #[test]
    fn equivalent_rows_with_reordered_and_escaped_attributes() {
        let mesh = model(
            r#"<mesh>
            <vertices>
              <vertex x="-2.5" y="3" z="1e2" />
              <vertex z='100' y="&#51;" x="-2.5" extra="ignored"/>
            </vertices>
            <triangles>
              <triangle v1="2" v2="0" v3="1" pid="4" p1="5" p2="6" p3="7"/>
              <triangle p2="6" v1="&#50;" p3="7" pid="4" v3='1' p1="5" v2="0"/>
              <triangle v1="2" v2="0" v3="1" />
            </triangles>
            <texture2dgroup>
              <tex2coord u="0.125" v="0.75"/>
              <tex2coord v="0.&#55;5" u='0.125'/>
            </texture2dgroup>
            </mesh>"#,
        )
        .unwrap();
        assert_eq!(mesh.vertices().unwrap(), &[Vec3::new(-2.5, 3., 100.); 2]);
        let faces = mesh.faces();
        assert_eq!(faces.len(), 3);
        for face in faces {
            assert_eq!(face.vertices, [2, 0, 1]);
        }
        for face in &faces[..2] {
            assert_eq!(face.group, 4);
            assert_eq!(face.properties, [5, 6, 7]);
        }
        assert_eq!(faces[2].group, INHERIT);
        assert_eq!(faces[2].properties, [INHERIT; 3]);
        let Rows::Texture(uv) = &mesh.child("texture2dgroup").unwrap().rows else {
            panic!()
        };
        assert_eq!(uv, &[[0.125, 0.25]; 2]);
    }

    #[test]
    fn invalid_rows_are_rejected_even_after_a_complete_attribute_list() {
        for xml in [
            r#"<vertices><vertex x="1" y="2" z="3" x="4"/></vertices>"#,
            r#"<vertices><vertex x="NaN" y="2" z="3"/></vertices>"#,
            r#"<triangles><triangle v1="0" v2="1" /></triangles>"#,
            r#"<triangles><triangle v1="0" v2="1" v3="-1"/></triangles>"#,
            r#"<triangles><triangle v1="0" v2="1" v3="2147483648"/></triangles>"#,
            r#"<triangles><triangle v1="0" v2="1" v3="2" p1="&bad;"/></triangles>"#,
            r#"<texture2dgroup><tex2coord u="0" v="1" bad/></texture2dgroup>"#,
        ] {
            assert!(matches!(model(xml), Err(Error::Input)), "{xml}");
        }
    }
}
