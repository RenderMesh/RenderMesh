use crate::plan::lighting::Light;
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{DVec3, Vec3, Vec4};
use std::f64::consts::TAU;

const CLOUD_CELL: f32 = 12.0;
const OVERWORLD: u32 = 1;
const VISIBLE: u32 = 2;
const CLOUDS: u32 = 4;
const SHADOWS: u32 = 8;
const REFLECTIONS: u32 = 16;
const RESET: u32 = 32;
const ILLUMINATE: u32 = 64;
const EMITTERS: u32 = 128;

const UPDATE_SKY: u32 = 1;
const SAMPLE_FRAME: u32 = 2;
pub(super) const REFLECT: u32 = 4;
pub(super) const GLOW: u32 = 8;
pub(super) const DIRECT: u32 = 16;
pub(super) const BOUNCE: u32 = 32;
pub(super) const STATIONARY: u32 = 64;
pub(super) const PREVIOUS_LIGHT: u32 = 128;

type Pixel = [f32; 4];

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Atmosphere {
    eye: [f64; 3],
    ticks: i64,
    partial: f32,
    sun_angle: f32,
    moon_angle: f32,
    rain: f32,
    sunlight: f32,
    moonlight: f32,
    shadow_radius: f32,
    indirect: f32,
    tint: Pixel,
    sky: [f32; 3],
    thunder: f32,
    horizon: [f32; 3],
    fog_range: f32,
    fog: [f32; 3],
    distance: f32,
    cloud_height: f32,
    cloud_range: f32,
    clouds: u32,
    flags: u32,
    phase: u32,
    phases: u32,
    skybox: u32,
    levels: u32,
    cloud_size: [u32; 2],
    dimensions: [u32; 2],
    emission: f32,
    bloom: f32,
    reserved: [u32; 2],
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct History {
    eye: [f64; 3],
    ticks: i64,
    pub clip: [f32; 16],
    partial: f32,
    angle: f32,
    skybox: u32,
    pub captured: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Sky {
    count: u32,
    pub flags: u32,
    phase: u32,
    valid: u32,
    lights: [Light; 2],
    radiance: [Pixel; 8],
    settings: [Pixel; 2],
    projection: [f32; 16],
    offset: Pixel,
}

impl Atmosphere {
    fn enabled(&self, flag: u32) -> bool {
        self.flags & flag != 0
    }

    fn celestial(&self, result: &mut Sky) {
        result.count = 0;
        if !self.enabled(OVERWORLD) {
            result.radiance[2..4].fill([0.0; 4]);
            return;
        }
        let grid = f64::from(self.shadow_radius) * 0.25;
        let origin = (DVec3::from_array(self.eye) / grid + DVec3::splat(0.5)).floor() * grid;
        let elevation = self.sun_angle.cos().max(0.0);
        let warm = (1.0 - 2.5 * elevation).max(0.0);
        let tint = Vec4::from_array(self.tint);
        let blend = tint.w.clamp(0.0, 1.0);
        let color = Vec3::new(1.0, 0.965 - 0.52 * warm, 0.91 - 0.78 * warm);
        let sun = color * (1.0 - blend) + tint.truncate() * blend;
        let power = self.sunlight * (2.35 + 1.1 * elevation);
        let phase = f64::from(self.phase) * (TAU / f64::from(self.phases));
        let moon = Vec3::new(0.46, 0.62, 1.0);
        let moonlight = self.moonlight * 0.21 * (0.5 + 0.5 * phase.cos()) as f32;
        let bodies = [
            (self.sun_angle, 0.075, power, sun),
            (self.moon_angle, 0.05, moonlight, moon),
        ];
        for (i, (angle, radius, energy, color)) in bodies.into_iter().enumerate() {
            let (sine, cosine) = angle.sin_cos();
            let fraction = (0.5 + 0.5 * cosine / radius).clamp(0.0, 1.0);
            let visible = fraction * fraction * (3.0 - 2.0 * fraction);
            let intensity = energy * self.rain * self.rain * visible;
            let axis = Vec3::new(sine, -cosine, 0.0);
            result.radiance[2 + i] = (-axis).extend(intensity).to_array();
            if intensity > 0.0 {
                result.lights[result.count as usize] = Light::celestial(
                    origin,
                    axis,
                    self.shadow_radius,
                    color,
                    intensity,
                    radius,
                    self.enabled(SHADOWS),
                );
                result.count += 1;
            }
        }
    }

    fn sky(&self, pixels: &mut [Pixel; 8]) {
        let atmosphere = self.enabled(OVERWORLD) && self.fog_range >= 0.0;
        if atmosphere {
            let weather = 1.0 - 0.5 * self.thunder;
            let rg = (0.5 + 0.5 * self.rain) * weather;
            let blue = (0.6 + 0.4 * self.rain) * weather;
            let sky = Vec3::from_array(self.sky) * Vec3::new(rg, rg, blue);
            pixels[0] = sky.extend(1.0).to_array();
            let distance = ((self.fog_range / 16.0).min(self.distance) / 32.0).clamp(0.0, 1.0);
            let weight = 1.0 - (0.25 + 0.75 * distance).sqrt().sqrt();
            pixels[1] = Vec3::from_array(self.horizon).extend(weight).to_array();
        } else {
            let fog = Vec3::from_array(self.fog).extend(0.0).to_array();
            pixels[0] = fog;
            pixels[1] = fog;
        }
        pixels[4] = if atmosphere && self.distance >= 4.0 {
            self.tint
        } else {
            [0.0; 4]
        };
        let [alpha, red, green, blue] = self.clouds.to_be_bytes();
        if atmosphere && self.enabled(CLOUDS) && alpha != 0 {
            pixels[5] = [red, green, blue, alpha].map(|v| f32::from(v) / 255.0);
            let [width, height] = self.cloud_size;
            let tick = (self.ticks % (i64::from(width) * 400)) as f32 + self.partial;
            let [x, y, z] = self.eye;
            pixels[6] = [
                ((x + f64::from(tick) * 0.03) % (f64::from(CLOUD_CELL) * f64::from(width))) as f32,
                ((z + 3.96) % (f64::from(CLOUD_CELL) * f64::from(height))) as f32,
                (f64::from(self.cloud_height) - y) as f32,
                (self.cloud_range * 16.0).max(16.0),
            ];
        } else {
            pixels[5..7].fill([0.0; 4]);
        }
        let [w, h] = self.dimensions;
        pixels[7] = [1.0 / w as f32, 1.0 / h as f32, 0.0, 0.0];
    }

    fn reuse_probe(&self, history: &History, cached: &[Pixel; 8], current: &[Pixel; 8]) -> bool {
        if self.skybox != history.skybox || self.enabled(RESET) {
            return false;
        }
        if cached == current {
            return true;
        }
        if self.ticks != history.ticks
            || self.eye != history.eye
            || cached[7] != current[7]
            || cached[5] != current[5]
            || cached[6][1..] != current[6][1..]
            || (cached[6][0] - current[6][0]).abs() > CLOUD_CELL / 512.0
            || cached[2][0].signum() != current[2][0].signum()
        {
            return false;
        }
        let angular_step = std::f32::consts::TAU * current[7][0].min(current[7][1] * 0.5);
        let tolerance = 1.0 / 4096.0;
        for i in [2, 3] {
            let delta = Vec4::from_array(cached[i]) - Vec4::from_array(current[i]);
            if delta.truncate().length_squared() > (angular_step / 32.0).powi(2)
                || delta.w.abs() > tolerance
            {
                return false;
            }
        }
        [0, 1, 4].into_iter().all(|i| {
            let delta = Vec4::from_array(cached[i]) - Vec4::from_array(current[i]);
            delta.abs().max_element() <= tolerance
        })
    }

    fn passes(&self) -> u32 {
        let mut flags = 0;
        if self.enabled(VISIBLE) {
            if self.enabled(REFLECTIONS) {
                flags |= REFLECT;
            }
            if self.bloom > 0.0 && self.enabled(EMITTERS) {
                flags |= GLOW;
            }
        }
        if self.enabled(ILLUMINATE) {
            flags |= DIRECT;
            if self.emission > 0.0 {
                flags |= BOUNCE;
            }
        }
        flags
    }
}

impl History {
    fn blend(&self, frame: &Atmosphere, offset: DVec3) -> f32 {
        if self.captured & REFLECT == 0
            || frame.enabled(RESET)
            || self.skybox != frame.skybox
            || (self.angle - frame.sun_angle).abs() > 0.025
        {
            return 0.0;
        }
        let elapsed = frame.ticks.saturating_sub(self.ticks) as f32 + frame.partial - self.partial;
        if !(-0.05..=5.0).contains(&elapsed) {
            return 0.0;
        }
        ((2.0 - offset.length()) / 1.75).clamp(0.0, 1.0) as f32
    }

    fn advance(&mut self, frame: &Atmosphere, sky: &mut Sky) {
        if sky.flags & REFLECT != 0 {
            let offset = DVec3::from_array(frame.eye) - DVec3::from_array(self.eye);
            let weight = self.blend(frame, offset);
            if weight > 0.0 {
                sky.flags |= SAMPLE_FRAME;
                sky.projection = self.clip;
                sky.offset = offset.as_vec3().extend(weight).to_array();
            }
        }
        if self.eye == frame.eye && !frame.enabled(RESET) && self.skybox == frame.skybox {
            sky.flags |= STATIONARY;
            sky.flags |= self.captured & PREVIOUS_LIGHT;
        }
        self.captured = 0;
        self.eye = frame.eye;
        self.skybox = frame.skybox;
        self.ticks = frame.ticks;
        self.partial = frame.partial;
        self.angle = frame.sun_angle;
    }
}

pub fn prepare(input: &[u8], _: &[u8], memory: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let [frame] = read::<Atmosphere>(input)? else {
        return Err(Error::Layout);
    };
    let [history] = write::<History>(memory)? else {
        return Err(Error::Layout);
    };
    let [sky] = write::<Sky>(output)? else {
        return Err(Error::Layout);
    };
    if frame.phases == 0
        || frame.phase >= frame.phases
        || frame.levels == 0
        || frame.cloud_size.contains(&0)
        || frame.dimensions.contains(&0)
        || !DVec3::from_array(frame.eye).is_finite()
        || !(frame.shadow_radius > 0.0 && frame.shadow_radius.is_finite())
    {
        return Err(Error::Input);
    }
    let previous = sky.radiance;
    sky.flags = frame.passes();
    frame.celestial(sky);
    if frame.enabled(VISIBLE) {
        frame.sky(&mut sky.radiance);
        sky.settings = [
            [1.0, 0.0, frame.indirect, (frame.levels - 1) as f32],
            [0.0, 1.0, 0.0, 0.0],
        ];
        if sky.valid != 0
            && sky.phase == frame.phase
            && frame.reuse_probe(history, &previous, &sky.radiance)
        {
            sky.radiance = previous;
        } else {
            sky.flags |= UPDATE_SKY;
        }
        sky.phase = frame.phase;
        sky.valid = 1;
    } else {
        sky.valid = 0;
    }
    history.advance(frame, sky);
    Ok(size_of::<Sky>())
}

const _: () = assert!(size_of::<Atmosphere>() == 192);
const _: () = assert!(size_of::<History>() == 112);
const _: () = assert!(size_of::<Sky>() == 400);
