use glam::{Mat3, Mat4, Vec3};

#[derive(Clone, Copy)]
pub(super) struct Transform {
    columns: [[f32; 4]; 4],
    normals: [[f32; 3]; 3],
    pub mirrored: bool,
    operation: u32,
}

impl Transform {
    pub fn new(world: Mat4, orthogonal: bool) -> Self {
        let upper = Mat3::from_mat4(world);
        let [a, b, c] = [upper.x_axis, upper.y_axis, upper.z_axis];
        let cofactor = a.cross(b);
        let det = cofactor.z * c.z + cofactor.y * c.y + cofactor.x * c.x;
        let normals = if orthogonal {
            upper
        } else {
            Mat3::from_cols(b.cross(c), c.cross(a), cofactor) * det.recip()
        };
        Self {
            columns: world.to_cols_array_2d(),
            normals: normals.to_cols_array_2d(),
            mirrored: det < 0.0,
            operation: if world == Mat4::IDENTITY {
                0
            } else if upper == Mat3::IDENTITY {
                1
            } else {
                2
            },
        }
    }
    pub fn mesh_from_model(&self) -> [f32; 9] {
        let inverse = Mat3::from_cols_array_2d(&self.normals).transpose();
        if inverse.is_finite() {
            inverse.to_cols_array()
        } else {
            [0.; 9]
        }
    }

    fn axis(&self, i: usize) -> Vec3 {
        Vec3::from_slice(&self.columns[i])
    }

    pub fn point(&self, [x, y, z]: [f32; 3]) -> Vec3 {
        match self.operation {
            0 => Vec3::new(x, y, z),
            1 => Vec3::new(x, y, z) + self.axis(3),
            _ => self.axis(0) * x + (self.axis(1) * y + (self.axis(2) * z + self.axis(3))),
        }
    }

    pub fn direction(&self, [x, y, z]: [f32; 3]) -> Vec3 {
        self.axis(0) * x + (self.axis(1) * y + self.axis(2) * z)
    }

    pub fn normal(&self, [x, y, z]: [f32; 3]) -> Vec3 {
        let [a, b, c] = self.normals.map(Vec3::from_array);
        a * x + (b * y + c * z)
    }
}

pub(super) fn length_squared(v: Vec3) -> f32 {
    v.x * v.x + (v.y * v.y + v.z * v.z)
}
