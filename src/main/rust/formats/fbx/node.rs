use crate::schema::{Error, Result};
use std::borrow::Cow;

pub(super) enum Value {
    Integer(i64),
    Number(f64),
    Text(String),
    Bytes(Vec<u8>),
    Indices(Vec<i32>),
    Floats(Vec<f32>),
    Precise(Vec<f64>),
    Times(Vec<i64>),
}

impl Value {
    fn integer(&self) -> Result<i64> {
        match self {
            Self::Integer(i) => Ok(*i),
            Self::Number(n) if n.is_finite() => Ok(*n as i64),
            _ => Err(Error::Input),
        }
    }

    fn number(&self) -> Result<f32> {
        match self {
            Self::Integer(i) => Ok(*i as f32),
            Self::Number(n) => Ok(*n as f32),
            _ => Err(Error::Input),
        }
    }
}

#[derive(Default)]
pub(super) struct Node {
    pub name: String,
    pub values: Vec<Value>,
    pub children: Vec<Node>,
}

impl Node {
    pub fn get(&self, key: &str) -> Option<&Self> {
        self.children.iter().find(|v| v.name == key)
    }

    pub fn require(&self, key: &str) -> Result<&Self> {
        self.get(key).ok_or(Error::Input)
    }

    pub fn property(&self, key: &str) -> Option<&Self> {
        self.get("Properties70")?
            .children
            .iter()
            .rev()
            .find(|v| v.text(0) == key)
    }

    pub fn scalar(&self, key: &str, default: f32) -> Result<f32> {
        self.property(key).map_or(Ok(default), |v| v.number(4))
    }

    pub fn text(&self, index: usize) -> &str {
        match self.values.get(index) {
            Some(Value::Text(s)) => s.split('\0').next().unwrap_or_default(),
            _ => "",
        }
    }

    pub fn label(&self) -> &str {
        let s = self.text(1);
        s.split_once("::").map_or(s, |(_, v)| v)
    }

    pub fn id(&self, index: usize) -> Result<i64> {
        self.values.get(index).ok_or(Error::Input)?.integer()
    }

    pub fn number(&self, index: usize) -> Result<f32> {
        self.values.get(index).ok_or(Error::Input)?.number()
    }

    pub fn floats(&self) -> Result<Cow<'_, [f32]>> {
        Ok(match self.values.as_slice() {
            [Value::Floats(v)] => Cow::Borrowed(v),
            [Value::Indices(v)] => Cow::Owned(v.iter().map(|&v| v as f32).collect()),
            [Value::Precise(v)] => Cow::Owned(v.iter().map(|&v| v as f32).collect()),
            _ => Cow::Owned(
                self.values
                    .iter()
                    .map(Value::number)
                    .collect::<Result<_>>()?,
            ),
        })
    }

    pub fn doubles(&self) -> Result<Cow<'_, [f64]>> {
        if let [Value::Precise(v)] = self.values.as_slice() {
            return Ok(Cow::Borrowed(v));
        }
        Ok(Cow::Owned(
            self.floats()?.iter().map(|&v| f64::from(v)).collect(),
        ))
    }

    pub fn ints(&self) -> Result<Cow<'_, [i32]>> {
        if let [Value::Indices(v)] = self.values.as_slice() {
            return Ok(Cow::Borrowed(v));
        }
        self.values
            .iter()
            .map(|v| i32::try_from(v.integer()?).map_err(|_| Error::Input))
            .collect::<Result<Vec<_>>>()
            .map(Cow::Owned)
    }

    pub fn times(&self) -> Result<Cow<'_, [i64]>> {
        if let [Value::Times(v)] = self.values.as_slice() {
            return Ok(Cow::Borrowed(v));
        }
        self.values
            .iter()
            .map(Value::integer)
            .collect::<Result<Vec<_>>>()
            .map(Cow::Owned)
    }
}
