use opus::{Application, Bitrate, Channels, Decoder, Encoder, Signal};

use crate::audio::settings::EncoderConfig;
use crate::audio::{AudioError, INTERNAL_SAMPLE_RATE, MAX_OPUS_PACKET_BYTES, OPUS_FRAME_SAMPLES};

fn codec_error(error: opus::Error) -> AudioError {
    AudioError::Codec(error.to_string())
}

fn validate_payload(payload: &[u8]) -> Result<(), AudioError> {
    if payload.is_empty() || payload.len() > MAX_OPUS_PACKET_BYTES {
        Err(AudioError::InvalidPacket)
    } else {
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EncodedFrame {
    pub seq: u64,
    pub payload: Vec<u8>,
}

pub struct OpusEncoder {
    encoder: Encoder,
    output: [u8; MAX_OPUS_PACKET_BYTES],
    next_seq: u64,
}

impl OpusEncoder {
    pub fn new(config: &EncoderConfig) -> Result<Self, AudioError> {
        let mut encoder = Encoder::new(INTERNAL_SAMPLE_RATE, Channels::Mono, Application::Voip)
            .map_err(codec_error)?;
        encoder
            .set_complexity(config.complexity)
            .map_err(codec_error)?;
        encoder
            .set_bitrate(Bitrate::Bits(config.bitrate_bps))
            .map_err(codec_error)?;
        encoder.set_signal(Signal::Voice).map_err(codec_error)?;
        encoder.set_vbr(true).map_err(codec_error)?;
        encoder
            .set_inband_fec(config.inband_fec)
            .map_err(codec_error)?;
        encoder
            .set_packet_loss_perc(config.packet_loss_percent)
            .map_err(codec_error)?;
        encoder.set_dtx(false).map_err(codec_error)?;
        Ok(Self {
            encoder,
            output: [0_u8; MAX_OPUS_PACKET_BYTES],
            next_seq: 0,
        })
    }

    pub fn encode_frame(
        &mut self,
        pcm: &[f32; OPUS_FRAME_SAMPLES],
    ) -> Result<EncodedFrame, AudioError> {
        let len = self
            .encoder
            .encode_float(pcm, &mut self.output)
            .map_err(codec_error)?;
        if len == 0 || len > MAX_OPUS_PACKET_BYTES {
            return Err(AudioError::Codec(
                "invalid encoded opus packet length".to_string(),
            ));
        }
        let frame = EncodedFrame {
            seq: self.next_seq,
            payload: self.output[..len].to_vec(),
        };
        self.next_seq = self.next_seq.saturating_add(1);
        Ok(frame)
    }

    pub fn next_sequence(&self) -> u64 {
        self.next_seq
    }

    pub fn set_next_sequence(&mut self, seq: u64) {
        self.next_seq = seq;
    }
}

pub struct OpusDecoder {
    decoder: Decoder,
}

impl OpusDecoder {
    pub fn new() -> Result<Self, AudioError> {
        let decoder = Decoder::new(INTERNAL_SAMPLE_RATE, Channels::Mono).map_err(codec_error)?;
        Ok(Self { decoder })
    }

    pub fn decode(&mut self, payload: &[u8]) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        validate_payload(payload)?;
        self.decode_with(payload, false)
    }

    pub fn decode_fec(
        &mut self,
        next_payload: &[u8],
    ) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        validate_payload(next_payload)?;
        self.decode_with(next_payload, true)
    }

    pub fn conceal_plc(&mut self) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        self.decode_with(&[], false)
    }

    fn decode_with(
        &mut self,
        payload: &[u8],
        fec: bool,
    ) -> Result<[f32; OPUS_FRAME_SAMPLES], AudioError> {
        let mut output = [0.0_f32; OPUS_FRAME_SAMPLES];
        let decoded = self
            .decoder
            .decode_float(payload, &mut output, fec)
            .map_err(codec_error)?;
        if decoded != OPUS_FRAME_SAMPLES {
            return Err(AudioError::Codec(format!(
                "unexpected opus frame size {decoded}"
            )));
        }
        Ok(output)
    }
}
