/// 48kHz mono PCM Voice Activity Detector + 3:1 low-pass decimation resampler (48kHz -> 16kHz)
/// designed to bridge Simple Voice Chat (`de.maxhenkel.voicechat.api`) straight into `whisper.cpp`.
pub struct VoiceBuffer {
    pcm48k: Vec<i16>,
    in_speech: bool,
    silent_frames: u32,
    speech_frames: u32,
    rms_threshold: f32,
    end_silence_frames: u32,
    max_samples: usize,
}

impl Default for VoiceBuffer {
    fn default() -> Self {
        Self::new(650.0, 20) // ~400 ms trailing silence at 20 ms Opus frames
    }
}

impl VoiceBuffer {
    pub fn new(rms_threshold: f32, end_silence_frames: u32) -> Self {
        Self {
            pcm48k: Vec::with_capacity(48_000 * 6),
            in_speech: false,
            silent_frames: 0,
            speech_frames: 0,
            rms_threshold,
            end_silence_frames,
            max_samples: 48_000 * 15, // cap at 15 seconds per utterance
        }
    }

    /// Pushes one 48kHz mono PCM frame (typically 960 samples = 20 ms from Simple Voice Chat).
    /// Returns `true` when an utterance finishes and is ready to drain as 16kHz PCM for Whisper.
    pub fn push_pcm48k(&mut self, frame: &[i16]) -> bool {
        if frame.is_empty() {
            return false;
        }
        let rms = frame_rms(frame);
        if rms >= self.rms_threshold {
            self.in_speech = true;
            self.silent_frames = 0;
            self.speech_frames += 1;
            let room = self.max_samples.saturating_sub(self.pcm48k.len());
            self.pcm48k.extend_from_slice(&frame[..frame.len().min(room)]);
            return self.pcm48k.len() >= self.max_samples;
        }

        if self.in_speech {
            self.silent_frames += 1;
            let room = self.max_samples.saturating_sub(self.pcm48k.len());
            self.pcm48k.extend_from_slice(&frame[..frame.len().min(room)]);
            if self.silent_frames >= self.end_silence_frames {
                let valid = self.speech_frames >= 5; // >= 100 ms of actual speech
                self.in_speech = false;
                self.silent_frames = 0;
                self.speech_frames = 0;
                if valid {
                    return true;
                }
                self.pcm48k.clear();
            }
        }
        false
    }

    /// Drains buffered 48kHz mono PCM downsampled cleanly 3:1 to 16kHz mono PCM for `whisper.cpp`.
    pub fn drain_pcm16k(&mut self) -> Vec<i16> {
        let out = downsample_48k_to_16k(&self.pcm48k);
        self.pcm48k.clear();
        out
    }
}

#[inline]
pub fn frame_rms(frame: &[i16]) -> f32 {
    if frame.is_empty() {
        return 0.0;
    }
    let sum_sq: f64 = frame.iter().map(|&s| (s as f64) * (s as f64)).sum();
    (sum_sq / frame.len() as f64).sqrt() as f32
}

/// 5-tap symmetric low-pass FIR decimation (48kHz -> 16kHz) preventing aliasing above 8kHz.
pub fn downsample_48k_to_16k(input: &[i16]) -> Vec<i16> {
    if input.len() < 3 {
        return Vec::new();
    }
    let out_len = input.len() / 3;
    let mut out = Vec::with_capacity(out_len);
    for i in 0..out_len {
        let c = i * 3 + 1;
        let s_m2 = input[c.saturating_sub(2)] as i32;
        let s_m1 = input[c.saturating_sub(1)] as i32;
        let s_0 = input[c] as i32;
        let s_p1 = input[(c + 1).min(input.len() - 1)] as i32;
        let s_p2 = input[(c + 2).min(input.len() - 1)] as i32;
        // Weights [1, 4, 6, 4, 1] / 16 (binomial low-pass filter)
        let filtered = (s_m2 + 4 * s_m1 + 6 * s_0 + 4 * s_p1 + s_p2 + 8) >> 4;
        out.push(filtered.clamp(i16::MIN as i32, i16::MAX as i32) as i16);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vad_detects_utterance_and_resamples_3_to_1() {
        let mut vb = VoiceBuffer::new(500.0, 3);
        let silence = vec![0i16; 960];
        let speech: Vec<i16> = (0..960)
            .map(|i| ((i as f32 * 0.05).sin() * 8000.0) as i16)
            .collect();

        assert!(!vb.push_pcm48k(&silence));
        for _ in 0..6 {
            assert!(!vb.push_pcm48k(&speech));
        }
        assert!(!vb.push_pcm48k(&silence));
        assert!(!vb.push_pcm48k(&silence));
        assert!(vb.push_pcm48k(&silence)); // 3rd silent frame ends utterance

        let pcm16 = vb.drain_pcm16k();
        assert_eq!(pcm16.len(), (9 * 960) / 3);
    }
}
