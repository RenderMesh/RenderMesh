use super::document::Document;
use super::textures::{Images, Maps};
use crate::formats::json::*;
use crate::formats::material::{Material, SINGLE_SIDED, UNLIT};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use std::collections::HashMap;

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

pub(super) struct Materials {
    variant: Option<u32>,
    materials: HashMap<Option<usize>, Usage>,
    images: Images,
}

impl Materials {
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
        Ok(Self {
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
        if let Some(&usage) = self.materials.get(&id) {
            return Ok(usage);
        }
        let mut maps = Maps {
            doc,
            scene,
            cache: &mut self.images,
            usage: Usage::default(),
        };
        let empty = Value::new_null();
        let info = match id {
            Some(index) => doc.root.entry("materials", index)?,
            None => &empty,
        };
        let legacy = id.and_then(|i| doc.root.extension("VRM")?.get("materialProperties")?.get(i));
        let material = match legacy.map(|v| maps.legacy(info, v)).transpose()?.flatten() {
            Some(material) => material,
            None => maps.material(info)?,
        };
        let mut usage = maps.usage;
        usage.toon = material.flags & MTOON != 0;
        usage.material = scene.materials.len() as u32;
        scene.materials.push(material);
        self.materials.insert(id, usage);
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

    fn material(&mut self, info: &Value) -> Result<Material> {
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
        let (mut flags, surface) = if let Some(toon) = toon {
            (MTOON, self.toon(info, toon)?)
        } else if unlit {
            (UNLIT, 0)
        } else if let Some(gloss) = gloss {
            (GLOSS, self.pbr(info, gloss, true)?)
        } else {
            (LAYERED, self.pbr(info, pbr, false)?)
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
            surface,
            name: self.scene.label(info.text("name").unwrap_or_default())?,
            cutoff: info.float("alphaCutoff", 0.5)?,
        })
    }

    fn pbr(&mut self, info: &Value, pbr: &Value, gloss: bool) -> Result<u32> {
        let mut data = Vec::with_capacity(40);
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
            return Ok(self.layer(&data));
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
        let coat = ext("KHR_materials_clearcoat");
        let strength = coat.float("clearcoatFactor", 0.0)?;
        data.push(strength.to_bits());
        if strength != 0.0 {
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
        data.push(amount.to_bits());
        if amount != 0.0 {
            data.extend([
                anisotropy.float("anisotropyRotation", 0.0)?.to_bits(),
                self.map(anisotropy, "anisotropyTexture")?,
            ]);
        }
        let sheen = ext("KHR_materials_sheen");
        let color = sheen.vec_or("sheenColorFactor", [0.0; 3])?;
        data.push(u32::from(color != [0.0; 3]));
        if color != [0.0; 3] {
            let roughness = sheen.float("sheenRoughnessFactor", 0.0)?;
            data.extend(color.map(f32::to_bits));
            data.extend([
                roughness.to_bits(),
                self.map(sheen, "sheenColorTexture")?,
                if roughness == 0.0 {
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
        if strength == 0.0
            || (high == 0.0
                && (low == high || iridescence.get("iridescenceThicknessTexture").is_none()))
        {
            data.push(0);
        } else {
            data.extend([
                strength.to_bits(),
                iridescence.float("iridescenceIor", 1.3)?.to_bits(),
                low.to_bits(),
                high.to_bits(),
                self.map(iridescence, "iridescenceTexture")?,
                if low == high {
                    0
                } else {
                    self.map(iridescence, "iridescenceThicknessTexture")?
                },
            ]);
        }
        let diffuse = ext("KHR_materials_diffuse_transmission");
        let scatter = diffuse.float("diffuseTransmissionFactor", 0.0)?;
        data.push(scatter.to_bits());
        if scatter != 0.0 {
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
        data.push(refract.to_bits());
        if refract != 0.0 {
            data.extend([
                self.map(transmission, "transmissionTexture")?,
                ext("KHR_materials_dispersion")
                    .float("dispersion", 0.0)?
                    .to_bits(),
            ]);
        }
        let volume = ext("KHR_materials_volume");
        let thickness = if scatter != 0.0 || refract != 0.0 {
            volume.float("thicknessFactor", 0.0)?
        } else {
            0.0
        };
        data.push(thickness.to_bits());
        if thickness != 0.0 {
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
        }
        Ok(self.layer(&data))
    }

    fn toon(&mut self, info: &Value, toon: &Value) -> Result<u32> {
        let mut data = Vec::with_capacity(28);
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
        Ok(self.layer(&data))
    }
}
