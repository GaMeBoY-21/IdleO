//! Each host's id, GPU and client certificate. One key pair serves them all: the control plane tells hosts apart by
//! certificate, and ten thousand keys would only measure this program.

use std::fmt::Write as _;
use std::fs;
use std::path::Path;

use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use rcgen::{
    CertificateParams, DistinguishedName, DnType, ExtendedKeyUsagePurpose, Issuer, KeyPair, KeyUsagePurpose, SanType,
    SerialNumber,
};
use rustls::pki_types::pem::PemObject;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use time::{Duration, OffsetDateTime};
use uuid::Uuid;

/// The file `run` reads: the shared key and the intermediate on the first line, then a host a line.
pub const IDENTITIES: &str = "identities.jsonl";

/// The GPUs the fleet has, in turn: model, memory in MB, and price in paise a minute.
const GPUS: [(&str, i32, i32); 4] = [
    ("NVIDIA GeForce RTX 4060 Laptop GPU", 8_188, 12),
    ("NVIDIA GeForce RTX 4070", 12_282, 18),
    ("NVIDIA GeForce RTX 4080 Laptop GPU", 12_282, 20),
    ("NVIDIA GeForce RTX 4090", 24_564, 40),
];

#[derive(Serialize, Deserialize)]
struct Shared {
    key: String,
    intermediate: String,
}

/// One host.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Host {
    /// Its id, which its certificate carries.
    pub id: Uuid,
    /// Its one GPU.
    pub gpu: String,
    /// The GPU's model.
    pub model: String,
    /// The GPU's memory.
    pub vram_mb: i32,
    certificate: String,
}

/// Every host, and what their TLS shares.
pub struct Identities {
    key: Vec<u8>,
    intermediate: Vec<u8>,
    /// The hosts.
    pub hosts: Vec<Host>,
}

impl Identities {
    /// Reads what `prepare` wrote.
    pub fn read(path: &Path) -> Result<Self, String> {
        let text = fs::read_to_string(path).map_err(|e| format!("{}: {e}", path.display()))?;
        let mut lines = text.lines();
        let bad = |e: &dyn std::fmt::Display| format!("{}: {e}", path.display());
        let shared: Shared = serde_json::from_str(lines.next().unwrap_or_default()).map_err(|e| bad(&e))?;
        Ok(Self {
            key: STANDARD.decode(shared.key).map_err(|e| bad(&e))?,
            intermediate: STANDARD.decode(shared.intermediate).map_err(|e| bad(&e))?,
            hosts: lines.map(serde_json::from_str).collect::<Result<_, _>>().map_err(|e| bad(&e))?,
        })
    }

    /// A host's certificate chain and key.
    pub fn of(&self, host: &Host) -> Result<(Vec<CertificateDer<'static>>, PrivateKeyDer<'static>), String> {
        let leaf = STANDARD.decode(&host.certificate).map_err(|e| e.to_string())?;
        Ok((vec![leaf.into(), self.intermediate.clone().into()], PrivatePkcs8KeyDer::from(self.key.clone()).into()))
    }
}

/// Makes `hosts` hosts with certificates from the CA, as the control plane's own enrolment issues them.
pub fn prepare(hosts: u32, ca_cert: &Path, ca_key: &Path, out: &Path) -> Result<(), String> {
    let read = |path: &Path| fs::read_to_string(path).map_err(|e| format!("{}: {e}", path.display()));
    let ca_pem = read(ca_cert)?;
    let ca_key = KeyPair::from_pem(&read(ca_key)?).map_err(|e| format!("the CA's key: {e}"))?;
    let issuer = Issuer::from_ca_cert_pem(&ca_pem, ca_key).map_err(|e| format!("the CA's certificate: {e}"))?;
    let intermediate = CertificateDer::from_pem_slice(ca_pem.as_bytes()).map_err(|e| e.to_string())?;
    let key = KeyPair::generate().map_err(|e| e.to_string())?;
    let now = OffsetDateTime::now_utc();
    let (not_before, not_after) = (now - Duration::hours(1), now + Duration::days(60));
    let shared = Shared { key: STANDARD.encode(key.serialize_der()), intermediate: STANDARD.encode(&intermediate) };
    let mut identities = serde_json::to_string(&shared).map_err(|e| e.to_string())? + "\n";
    let mut csv = String::new();
    for (n, (model, vram_mb, price)) in (0..hosts).zip(GPUS.iter().copied().cycle()) {
        let id = Uuid::now_v7();
        let serial = id.as_u128() >> 8;
        let mut params = CertificateParams::default();
        let mut name = DistinguishedName::new();
        name.push(DnType::CommonName, id.to_string());
        params.distinguished_name = name;
        params.subject_alt_names =
            vec![SanType::URI(format!("urn:idleo:host:{id}").try_into().map_err(|e: rcgen::Error| e.to_string())?)];
        params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
        params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ClientAuth];
        params.serial_number = Some(SerialNumber::from_slice(&serial.to_be_bytes()[1..]));
        (params.not_before, params.not_after) = (not_before, not_after);
        let certificate = params.signed_by(&key, &issuer).map_err(|e| e.to_string())?;
        let fingerprint = Sha256::digest(certificate.der()).iter().fold(String::new(), |mut hex, byte| {
            let _ = write!(hex, "{byte:02x}");
            hex
        });
        let gpu = format!("GPU-{}", Uuid::now_v7());
        let _ = writeln!(csv, "{n},{id},{serial},{fingerprint},{gpu},{model},{vram_mb},{price}");
        let host = Host {
            id,
            gpu,
            model: model.to_owned(),
            vram_mb,
            certificate: STANDARD.encode(certificate.der().as_ref()),
        };
        identities += &serde_json::to_string(&host).map_err(|e| e.to_string())?;
        identities.push('\n');
    }
    fs::create_dir_all(out).map_err(|e| e.to_string())?;
    fs::write(out.join(IDENTITIES), identities).map_err(|e| e.to_string())?;
    fs::write(out.join("hosts.csv"), csv).map_err(|e| e.to_string())?;
    println!("{hosts} hosts in {}", out.display());
    Ok(())
}
