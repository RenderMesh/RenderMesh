use super::document::Document;
use super::textures::{Images, Maps};
use crate::formats::json::*;
use crate::formats::material::{Material, SINGLE_SIDED, UNLIT, layers};
use crate::formats::scene::Scene;
use crate::formats::transform::Transform;
use crate::schema::{Error, Result};
use std::collections::{HashMap, HashSet};

const LINEAR: u32 = 256;
const ANIMATED: u32 = 512;
const VARIANTS: &str = "KHR_materials_variants";
pub(super) const LAYERED: u32 = 16;
pub(super) const GLOSS: u32 = 32;
pub(super) const MTOON: u32 = 64;

#[derive(Default, Clone, Copy)]
pub(super) struct Usage {
    pub material: u32,
    pub primary: u32,
    pub secondary: Option<u32>,
    pub required: bool,
    pub toon: bool,
}

impl Usage {
    pub fn include(&mut self, uv: u32) -> Result<()> {
        if !self.required {
            self.primary = uv;
            self.required = true;
        } else if uv != self.primary && *self.secondary.get_or_insert(uv) != uv {
            return Err(Error::Input);
        }
        Ok(())
    }
}

struct Cached {
    usage: Usage,
    volume: Option<Box<VolumeVariants>>,
}

struct VolumeVariants {
    offset: usize,
    size: usize,
    by_transform: HashMap<[u32; 9], u32>,
    indices: Vec<u32>,
}

fn volume_matrix(transform: &Transform) -> [u32; 9] {
    transform
        .mesh_from_model()
        .map(|value| if value == 0.0 { 0 } else { value.to_bits() })
}

impl Cached {
    fn select(&mut self, scene: &mut Scene, transform: &Transform) -> Result<Usage> {
        let Some(volume) = &mut self.volume else {
            return Ok(self.usage);
        };
        let key = volume_matrix(transform);
        let material = if let Some(&id) = volume.by_transform.get(&key) {
            id
        } else {
            let mut material = scene.materials[self.usage.material as usize];
            let start = material.surface as usize - 1;
            let next = scene.layers.len();
            material.surface = u32::try_from(next + 1).map_err(|_| Error::Capacity)?;
            scene.layers.extend_from_within(start..start + volume.size);
            let offset = next + volume.offset;
            scene.layers[offset..offset + 9].copy_from_slice(&key);
            let id = u32::try_from(scene.materials.len()).map_err(|_| Error::Capacity)?;
            scene.materials.push(material);
            volume.indices.push(id);
            volume.by_transform.insert(key, id);
            id
        };
        Ok(Usage {
            material,
            ..self.usage
        })
    }
}

pub(super) struct Materials {
    variant: Option<u32>,
    materials: HashMap<Option<usize>, Cached>,
    images: Images,
    animated: HashSet<usize>,
}

impl Materials {
    pub(super) fn material_indices(&self, source: usize) -> Option<&[u32]> {
        let cached = self.materials.get(&Some(source))?;
        Some(match &cached.volume {
            Some(volume) => &volume.indices,
            None => std::slice::from_ref(&cached.usage.material),
        })
    }

    pub fn new(root: &Value, scene: &mut Scene, selected: Option<&str>) -> Result<Self> {
        let mut variant = None;
        if let Some(info) = root.extension(VARIANTS) {
            for (index, item) in info.list("variants")?.iter().enumerate() {
                let name = item.text("name").ok_or(Error::Input)?;
                if variant.is_none() && selected == Some(name) {
                    variant = Some(index as u32);
                }
                let label = scene.label(name)?;
                scene.variants.push(label);
            }
        }
        if selected.is_some() && variant.is_none() {
            return Err(Error::Input);
        }
        let mut animated = HashSet::new();
        for clip in root.list("animations")? {
            for channel in clip.list("channels")? {
                if let Some(pointer) = channel
                    .get("target")
                    .and_then(|v| v.extension("KHR_animation_pointer"))
                    .and_then(|v| v.text("pointer"))
                    .and_then(|v| v.strip_prefix("/materials/"))
                    .and_then(|v| v.split_once('/'))
                {
                    animated.insert(pointer.0.parse().map_err(|_| Error::Input)?);
                }
            }
        }
        Ok(Self {
            animated,
            variant,
            materials: HashMap::new(),
            images: Images::default(),
        })
    }

    pub fn select(
        &mut self,
        doc: &Document<'_>,
        scene: &mut Scene,
        primitive: &Value,
        transform: &Transform,
    ) -> Result<Usage> {
        let mut id = primitive.index_of("material")?;
        if let Some(index) = self.variant
            && let Some(info) = primitive.extension(VARIANTS)
        {
            'maps: for mapping in info.list("mappings")? {
                for v in mapping.list("variants")? {
                    if v.unsigned()? == index {
                        id = mapping.index_of("material")?;
                        break 'maps;
                    }
                }
            }
        }
        if let Some(cached) = self.materials.get_mut(&id) {
            return cached.select(scene, transform);
        }
        let mut maps = Maps {
            doc,
            scene,
            cache: &mut self.images,
            usage: Usage::default(),
            volume_offset: None,
        };
        let empty = Value::new_null();
        let info = match id {
            Some(index) => doc.root.entry("materials", index)?,
            None => &empty,
        };
        let legacy = id.and_then(|i| doc.root.extension("VRM")?.get("materialProperties")?.get(i));
        let material = match legacy.map(|v| maps.legacy(info, v)).transpose()?.flatten() {
            Some(material) => material,
            None => maps.material(info, id.is_some_and(|i| self.animated.contains(&i)))?,
        };
        let mut usage = maps.usage;
        let volume_offset = maps.volume_offset;
        usage.toon = material.flags & MTOON != 0;
        usage.material = scene.materials.len() as u32;
        scene.materials.push(material);
        let volume = volume_offset.map(|offset| {
            let start = material.surface as usize - 1;
            let key = volume_matrix(transform);
            scene.layers[start + offset..start + offset + 9].copy_from_slice(&key);
            Box::new(VolumeVariants {
                offset,
                size: scene.layers.len() - start,
                by_transform: HashMap::from([(key, usage.material)]),
                indices: vec![usage.material],
            })
        });
        self.materials.insert(id, Cached { usage, volume });
        Ok(usage)
    }
}

fn emission(info: &Value) -> Result<[f32; 3]> {
    let strength = info
        .extension("KHR_materials_emissive_strength")
        .map_or(Ok(1.0), |v| v.float("emissiveStrength", 1.0))?;
    if strength < 0.0 {
        return Err(Error::Input);
    }
    Ok(info
        .vec_or("emissiveFactor", [0.0; 3])?
        .map(|x| x * strength))
}

fn factor(info: &Value, map: &str, key: &str) -> Result<f32> {
    info.get(map).map_or(Ok(1.0), |v| v.float(key, 1.0))
}

impl Maps<'_, '_> {
    pub fn layer(&mut self, data: &[u32]) -> u32 {
        let start = self.scene.layers.len() as u32;
        self.scene.layers.extend_from_slice(data);
        start + 1
    }

    fn material(&mut self, info: &Value, animated: bool) -> Result<Material> {
        let toon = info
            .extension("VRMC_materials_mtoon")
            .filter(|v| matches!(v.text("specVersion"), Some("1.0" | "1.0-beta")));
        let unlit = toon.is_none() && info.extension("KHR_materials_unlit").is_some();
        let gloss = info
            .extension("KHR_materials_pbrSpecularGlossiness")
            .filter(|_| !unlit && toon.is_none());
        let empty = Value::new_null();
        let pbr = info.get("pbrMetallicRoughness").unwrap_or(&empty);
        let (color, texture) = if let Some(gloss) = gloss {
            (
                gloss.vec_or("diffuseFactor", [1.0; 4])?,
                self.map(gloss, "diffuseTexture")?,
            )
        } else {
            (
                pbr.vec_or("baseColorFactor", [1.0; 4])?,
                self.map(pbr, "baseColorTexture")?,
            )
        };
        let mut data = Vec::with_capacity(32);
        data.extend(color.map(f32::to_bits));
        let mut flags = LINEAR | if animated { ANIMATED } else { 0 };
        flags |= if let Some(toon) = toon {
            self.toon(info, toon, &mut data)?;
            MTOON
        } else if unlit {
            UNLIT
        } else {
            self.pbr(
                info,
                gloss.unwrap_or(pbr),
                gloss.is_some(),
                animated,
                &mut data,
            )?;
            if gloss.is_some() { GLOSS } else { LAYERED }
        };
        if info.get("doubleSided").and_then(|v| v.as_bool()) != Some(true) {
            flags |= SINGLE_SIDED;
        }
        let alpha = match info.text("alphaMode") {
            Some("OPAQUE") | None => 0,
            Some("MASK") => 1,
            Some("BLEND") => 2,
            _ => return Err(Error::Input),
        };
        Ok(Material {
            color: crate::formats::vertices::color(color),
            alpha,
            texture,
            flags,
            surface: self.layer(&data),
            name: self.scene.label(info.text("name").unwrap_or_default())?,
            cutoff: info.float("alphaCutoff", 0.5)?,
        })
    }

    fn pbr(
        &mut self,
        info: &Value,
        pbr: &Value,
        gloss: bool,
        animated: bool,
        data: &mut Vec<u32>,
    ) -> Result<()> {
        let normal = self.map(info, "normalTexture")?;
        let properties = self.map(
            pbr,
            if gloss {
                "specularGlossinessTexture"
            } else {
                "metallicRoughnessTexture"
            },
        )?;
        let ao = self.map(info, "occlusionTexture")?;
        let light = self.map(info, "emissiveTexture")?;
        data.extend([
            properties,
            normal,
            factor(info, "normalTexture", "scale")?.to_bits(),
            ao,
            factor(info, "occlusionTexture", "strength")?.to_bits(),
        ]);
        data.extend(emission(info)?.map(f32::to_bits));
        data.push(light);
        if gloss {
            data.extend(pbr.vec_or("specularFactor", [1.0; 3])?.map(f32::to_bits));
            data.push(pbr.float("glossinessFactor", 1.0)?.to_bits());
            return Ok(());
        }
        data.extend([
            pbr.float("metallicFactor", 1.0)?.to_bits(),
            pbr.float("roughnessFactor", 1.0)?.to_bits(),
        ]);
        let empty = Value::new_null();
        let ext = |key| info.extension(key).unwrap_or(&empty);
        let ior = ext("KHR_materials_ior").float("ior", 1.5)?;
        let specular = ext("KHR_materials_specular");
        data.extend([
            ior.to_bits(),
            specular.float("specularFactor", 1.0)?.to_bits(),
        ]);
        data.extend(
            specular
                .vec_or("specularColorFactor", [1.0; 3])?
                .map(f32::to_bits),
        );
        data.extend([
            self.map(specular, "specularTexture")?,
            self.map(specular, "specularColorTexture")?,
        ]);
        let mask = data.len();
        data.push(0);
        let active =
            |name: &str, enabled: bool| enabled || animated && info.extension(name).is_some();
        let coat = ext("KHR_materials_clearcoat");
        let strength = coat.float("clearcoatFactor", 0.0)?;
        if active("KHR_materials_clearcoat", strength != 0.0) {
            data[mask] |= layers::COAT;
            data.push(strength.to_bits());
            data.extend([
                coat.float("clearcoatRoughnessFactor", 0.0)?.to_bits(),
                self.map(coat, "clearcoatTexture")?,
                self.map(coat, "clearcoatRoughnessTexture")?,
                self.map(coat, "clearcoatNormalTexture")?,
                factor(coat, "clearcoatNormalTexture", "scale")?.to_bits(),
            ]);
        }
        let anisotropy = ext("KHR_materials_anisotropy");
        let amount = anisotropy.float("anisotropyStrength", 0.0)?;
        if active("KHR_materials_anisotropy", amount != 0.0) {
            data[mask] |= layers::ANISOTROPY;
            data.push(amount.to_bits());
            data.extend([
                anisotropy.float("anisotropyRotation", 0.0)?.to_bits(),
                self.map(anisotropy, "anisotropyTexture")?,
            ]);
        }
        let sheen = ext("KHR_materials_sheen");
        let color = sheen.vec_or("sheenColorFactor", [0.0; 3])?;
        if active("KHR_materials_sheen", color != [0.0; 3]) {
            data[mask] |= layers::SHEEN;
            let roughness = sheen.float("sheenRoughnessFactor", 0.0)?;
            data.extend(color.map(f32::to_bits));
            data.extend([
                roughness.to_bits(),
                self.map(sheen, "sheenColorTexture")?,
                if !animated && roughness == 0.0 {
                    0
                } else {
                    self.map(sheen, "sheenRoughnessTexture")?
                },
            ]);
        }
        let iridescence = ext("KHR_materials_iridescence");
        let strength = iridescence.float("iridescenceFactor", 0.0)?;
        let low = iridescence.float("iridescenceThicknessMinimum", 100.0)?;
        let high = iridescence.float("iridescenceThicknessMaximum", 400.0)?;
        let film =
            high != 0.0 || low != 0.0 && iridescence.get("iridescenceThicknessTexture").is_some();
        if active("KHR_materials_iridescence", strength != 0.0 && film) {
            data[mask] |= layers::FILM;
            data.extend([
                strength.to_bits(),
                iridescence.float("iridescenceIor", 1.3)?.to_bits(),
                low.to_bits(),
                high.to_bits(),
                self.map(iridescence, "iridescenceTexture")?,
                if !animated && low == high {
                    0
                } else {
                    self.map(iridescence, "iridescenceThicknessTexture")?
                },
            ]);
        }
        let diffuse = ext("KHR_materials_diffuse_transmission");
        let scatter = diffuse.float("diffuseTransmissionFactor", 0.0)?;
        if active("KHR_materials_diffuse_transmission", scatter != 0.0) {
            data[mask] |= layers::DIFFUSE;
            data.push(scatter.to_bits());
            data.extend(
                diffuse
                    .vec_or("diffuseTransmissionColorFactor", [1.0; 3])?
                    .map(f32::to_bits),
            );
            data.extend([
                self.map(diffuse, "diffuseTransmissionTexture")?,
                self.map(diffuse, "diffuseTransmissionColorTexture")?,
            ]);
        }
        let transmission = ext("KHR_materials_transmission");
        let refract = transmission.float("transmissionFactor", 0.0)?;
        if active("KHR_materials_transmission", refract != 0.0) {
            data[mask] |= layers::TRANSMISSION;
            data.push(refract.to_bits());
            data.extend([
                self.map(transmission, "transmissionTexture")?,
                ext("KHR_materials_dispersion")
                    .float("dispersion", 0.0)?
                    .to_bits(),
            ]);
        }
        let volume = ext("KHR_materials_volume");
        let thickness = if animated || scatter != 0.0 || refract != 0.0 {
            volume.float("thicknessFactor", 0.0)?
        } else {
            0.0
        };
        if active("KHR_materials_volume", thickness != 0.0) {
            data[mask] |= layers::VOLUME;
            data.push(thickness.to_bits());
            data.push(self.map(volume, "thicknessTexture")?);
            data.extend(
                volume
                    .vec_or("attenuationColor", [1.0; 3])?
                    .map(f32::to_bits),
            );
            data.push(
                volume
                    .float("attenuationDistance", f32::INFINITY)?
                    .to_bits(),
            );
            self.volume_offset = Some(data.len());
            data.extend([0; 9]);
        }
        let retro = ext("KHR_materials_retroreflection");
        let weight = retro.float("retroreflectionFactor", 0.0)?;
        if active("KHR_materials_retroreflection", weight != 0.0) {
            data[mask] |= layers::RETRO;
            data.extend([weight.to_bits(), self.map(retro, "retroreflectionTexture")?]);
        }
        let medium = ext("KHR_materials_scatter");
        let strength = medium.float("scatterStrengthFactor", 0.0)?;
        if data[mask] & layers::TRANSMISSION != 0
            && active("KHR_materials_scatter", strength != 0.0)
        {
            data[mask] |= layers::SCATTER;
            data.push(strength.to_bits());
            data.extend(
                medium
                    .vec_or("multiscatterColorFactor", [1.0; 3])?
                    .map(f32::to_bits),
            );
            data.extend([
                medium.float("scatterAnisotropy", 0.0)?.to_bits(),
                self.map(medium, "scatterStrengthTexture")?,
                self.map(medium, "multiscatterColorTexture")?,
            ]);
        }
        Ok(())
    }

    fn toon(&mut self, info: &Value, toon: &Value, data: &mut Vec<u32>) -> Result<()> {
        data.extend(toon.vec_or("shadeColorFactor", [0.0; 3])?.map(f32::to_bits));
        data.extend([
            self.map(toon, "shadeMultiplyTexture")?,
            toon.float("shadingShiftFactor", 0.0)?.to_bits(),
            self.map(toon, "shadingShiftTexture")?,
            factor(toon, "shadingShiftTexture", "scale")?.to_bits(),
            toon.float("shadingToonyFactor", 0.9)?.to_bits(),
            toon.float("giEqualizationFactor", 0.9)?.to_bits(),
            self.map(info, "normalTexture")?,
            factor(info, "normalTexture", "scale")?.to_bits(),
        ]);
        data.extend(emission(info)?.map(f32::to_bits));
        data.push(self.map(info, "emissiveTexture")?);
        let rim = toon.vec_or("parametricRimColorFactor", [0.0; 3])?;
        let cap = toon
            .get("matcapTexture")
            .map_or(Ok(0), |v| self.read(v, false))?;
        let active = rim != [0.0; 3] || cap != 0;
        data.push(u32::from(active));
        if active {
            data.extend(rim.map(f32::to_bits));
            data.extend([
                toon.float("parametricRimFresnelPowerFactor", 5.0)?
                    .to_bits(),
                toon.float("parametricRimLiftFactor", 0.0)?.to_bits(),
                self.map(toon, "rimMultiplyTexture")?,
                toon.float("rimLightingMixFactor", 1.0)?.to_bits(),
                cap,
            ]);
            data.extend(toon.vec_or("matcapFactor", [1.0; 3])?.map(f32::to_bits));
        }
        Ok(())
    }
}
