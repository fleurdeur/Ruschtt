//! GPU present path (feature `gpu`, wgpu 24): uploads a CPU-rendered frame
//! to a texture, draws it through a WGSL fullscreen pass, and reads back.
//! The CPU renderer (`render.rs`) remains the frame producer; this module
//! is the seam where a wgpu-native renderer plugs in. All entry points
//! degrade gracefully when no adapter is available (headless CI).

use crate::image::RgbaImage;

pub struct GpuContext {
    device: wgpu::Device,
    queue: wgpu::Queue,
    pub adapter_info: String,
}

impl GpuContext {
    pub fn new_headless() -> Option<GpuContext> {
        futures_lite::future::block_on(Self::new_headless_async())
    }

    async fn new_headless_async() -> Option<GpuContext> {
        let instance = wgpu::Instance::default();
        let adapter = instance
            .request_adapter(&wgpu::RequestAdapterOptions { power_preference: wgpu::PowerPreference::HighPerformance, compatible_surface: None, force_fallback_adapter: false })
            .await?;
        let info = adapter.get_info();
        let (device, queue) = adapter
            .request_device(&wgpu::DeviceDescriptor {
                label: Some("ruschtt"),
                required_features: wgpu::Features::empty(),
                required_limits: wgpu::Limits::downlevel_defaults(),
                memory_hints: wgpu::MemoryHints::Performance,
            }, None)
            .await
            .ok()?;
        Some(GpuContext { device, queue, adapter_info: format!("{} ({:?})", info.name, info.backend) })
    }

    /// Round-trip an image through the GPU (upload → fullscreen WGSL pass →
    /// readback). Returns the processed image; identity for plain blits.
    pub fn blit_rgba(&self, image: &RgbaImage) -> Result<RgbaImage, String> {
        let (w, h) = (image.w as u32, image.h as u32);
        if w == 0 || h == 0 {
            return Ok(image.clone());
        }
        let texture = self.device.create_texture(&wgpu::TextureDescriptor {
            label: Some("ruschtt-frame"),
            size: wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8Unorm,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST | wgpu::TextureUsages::COPY_SRC | wgpu::TextureUsages::RENDER_ATTACHMENT,
            view_formats: &[],
        });
        self.queue.write_texture(
            wgpu::ImageCopyTexture { texture: &texture, mip_level: 0, origin: wgpu::Origin3d::ZERO, aspect: wgpu::TextureAspect::All },
            &image.px,
            wgpu::ImageDataLayout { offset: 0, bytes_per_row: Some(w * 4), rows_per_image: Some(h) },
            wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
        );
        let out_tex = self.device.create_texture(&wgpu::TextureDescriptor {
            label: Some("ruschtt-out"),
            size: wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8Unorm,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
            view_formats: &[],
        });
        let shader = self.device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("ruschtt-present"),
            source: wgpu::ShaderSource::Wgsl(
                r#"
                @group(0) @binding(0) var frame: texture_2d<f32>;
                @group(0) @binding(1) var samp: sampler;
                struct VsOut { @builtin(position) pos: vec4<f32>, @location(0) uv: vec2<f32> };
                @vertex fn vs(@builtin(vertex_index) i: u32) -> VsOut {
                    var p = array<vec2<f32>, 3>(vec2<f32>(-1.0, -1.0), vec2<f32>(3.0, -1.0), vec2<f32>(-1.0, 3.0));
                    var uv = array<vec2<f32>, 3>(vec2<f32>(0.0, 1.0), vec2<f32>(2.0, 1.0), vec2<f32>(0.0, -1.0));
                    var o: VsOut;
                    o.pos = vec4<f32>(p[i], 0.0, 1.0);
                    o.uv = uv[i];
                    return o;
                }
                @fragment fn fs(in: VsOut) -> @location(0) vec4<f32> {
                    return textureSample(frame, samp, in.uv);
                }
                "#
                .into(),
            ),
        });
        let sampler = self.device.create_sampler(&wgpu::SamplerDescriptor { label: Some("ruschtt-sampler"), mag_filter: wgpu::FilterMode::Linear, min_filter: wgpu::FilterMode::Linear, ..Default::default() });
        let view = texture.create_view(&wgpu::TextureViewDescriptor::default());
        let bind_group_layout = self.device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("ruschtt-bgl"),
            entries: &[
                wgpu::BindGroupLayoutEntry { binding: 0, visibility: wgpu::ShaderStages::FRAGMENT, ty: wgpu::BindingType::Texture { sample_type: wgpu::TextureSampleType::Float { filterable: true }, view_dimension: wgpu::TextureViewDimension::D2, multisampled: false }, count: None },
                wgpu::BindGroupLayoutEntry { binding: 1, visibility: wgpu::ShaderStages::FRAGMENT, ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering), count: None },
            ],
        });
        let bind_group = self.device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("ruschtt-bg"),
            layout: &bind_group_layout,
            entries: &[
                wgpu::BindGroupEntry { binding: 0, resource: wgpu::BindingResource::TextureView(&view) },
                wgpu::BindGroupEntry { binding: 1, resource: wgpu::BindingResource::Sampler(&sampler) },
            ],
        });
        let pipeline_layout = self.device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor { label: Some("ruschtt-pl"), bind_group_layouts: &[&bind_group_layout], push_constant_ranges: &[] });
        let pipeline = self.device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("ruschtt-present-pipe"),
            layout: Some(&pipeline_layout),
            vertex: wgpu::VertexState { module: &shader, entry_point: Some("vs"), buffers: &[], compilation_options: Default::default() },
            fragment: Some(wgpu::FragmentState { module: &shader, entry_point: Some("fs"), targets: &[Some(wgpu::ColorTargetState { format: wgpu::TextureFormat::Rgba8Unorm, blend: None, write_mask: wgpu::ColorWrites::ALL })], compilation_options: Default::default() }),
            primitive: wgpu::PrimitiveState { topology: wgpu::PrimitiveTopology::TriangleList, ..Default::default() },
            depth_stencil: None,
            multisample: wgpu::MultisampleState::default(),
            multiview: None,
            cache: None,
        });
        let out_view = out_tex.create_view(&wgpu::TextureViewDescriptor::default());
        let mut encoder = self.device.create_command_encoder(&wgpu::CommandEncoderDescriptor { label: Some("ruschtt-enc") });
        {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("ruschtt-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view: &out_view,
                    resolve_target: None,
                    ops: wgpu::Operations { load: wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT), store: wgpu::StoreOp::Store },
                })],
                depth_stencil_attachment: None,
                timestamp_writes: None,
                occlusion_query_set: None,
            });
            pass.set_pipeline(&pipeline);
            pass.set_bind_group(0, &bind_group, &[]);
            pass.draw(0..3, 0..1);
        }
        let padded_row = ((w * 4) + 255) / 256 * 256;
        let buffer_size = (padded_row * h) as u64;
        let readback = self.device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("ruschtt-readback"),
            size: buffer_size,
            usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
            mapped_at_creation: false,
        });
        encoder.copy_texture_to_buffer(
            wgpu::ImageCopyTexture { texture: &out_tex, mip_level: 0, origin: wgpu::Origin3d::ZERO, aspect: wgpu::TextureAspect::All },
            wgpu::ImageCopyBuffer { buffer: &readback, layout: wgpu::ImageDataLayout { offset: 0, bytes_per_row: Some(padded_row), rows_per_image: Some(h) } },
            wgpu::Extent3d { width: w, height: h, depth_or_array_layers: 1 },
        );
        self.queue.submit(Some(encoder.finish()));
        let slice = readback.slice(..);
        let (sender, receiver) = std::sync::mpsc::channel::<Result<(), wgpu::BufferAsyncError>>();
        slice.map_async(wgpu::MapMode::Read, move |r| {
            let _ = sender.send(r);
        });
        self.device.poll(wgpu::Maintain::Wait);
        receiver.recv().map_err(|_| "gpu readback channel closed".to_string())?.map_err(|e| format!("gpu map failed: {e:?}"))?;
        let data = slice.get_mapped_range();
        let mut px = vec![0u8; (w * h * 4) as usize];
        for y in 0..h as usize {
            let src_row = &data[y * padded_row as usize..y * padded_row as usize + (w * 4) as usize];
            px[y * w as usize * 4..(y + 1) * w as usize * 4].copy_from_slice(src_row);
        }
        drop(data);
        readback.unmap();
        Ok(RgbaImage { w: image.w, h: image.h, px })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gpu_roundtrip() {
        let Some(ctx) = GpuContext::new_headless() else {
            eprintln!("skipping gpu test: no adapter");
            return;
        };
        eprintln!("adapter: {}", ctx.adapter_info);
        let mut img = RgbaImage::new(8, 8, [200, 30, 60, 255]);
        img.set(3, 3, [0, 255, 0, 255]);
        let out = ctx.blit_rgba(&img).unwrap();
        assert_eq!((out.w, out.h), (8, 8));
        let c = out.get(3, 3);
        // Linear filtering at texel centers is exact for interior pixels.
        assert!(c[1] > 200, "{c:?}");
        let corner = out.get(0, 0);
        assert!(corner[0] > 180 && corner[2] > 40, "{corner:?}");
    }
}
