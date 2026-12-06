//! The sealed Linux image's own signed manifest (ADR 0034, ADR 0035): `idleo-distro-<version>.manifest.json`, written by
//! `scripts/build-distro.sh` and signed with the release key over its exact bytes. It binds the tarball (its name, size and
//! SHA-256) and what's in it to the key the image was built for, from the build to the release: `scripts/release/publish.sh`
//! names only a tarball that verifies, so neither a file changed on the way nor a development image (whose blocklist only the
//! development key checks) can go out in a real release. A laptop then checks the same SHA-256 from the signed release
//! manifest ([`crate::manifest`]).

use std::path::Path;

use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use serde::Deserialize;

use crate::download::sha256_file;

/// What the manifest says about the tarball. Its other fields (the base, the packages) are for people and the bill of
/// materials.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DistroManifest {
    /// The image's version (`agent/distro/VERSION`).
    pub version: String,
    /// The tarball's file name.
    pub tarball: String,
    /// Its SHA-256, lowercase hex.
    pub sha256: String,
    /// Its size in bytes.
    pub size_bytes: u64,
}

/// Checks `signature` over the manifest's `bytes` with the raw public key `key`, then that `tarball` is the file it names.
///
/// # Errors
/// In plain words, if the signature, the manifest or the tarball isn't right.
pub async fn verify(bytes: &[u8], signature: &[u8], key: &[u8; 32], tarball: &Path) -> Result<DistroManifest, String> {
    let refused = || "the image's signature doesn't verify against this release key".to_owned();
    let key = VerifyingKey::from_bytes(key).map_err(|_| refused())?;
    let signature = Signature::from_slice(signature).map_err(|_| refused())?;
    key.verify(bytes, &signature).map_err(|_| refused())?;
    let manifest: DistroManifest =
        serde_json::from_slice(bytes).map_err(|e| format!("the image's manifest isn't valid: {e}"))?;
    if tarball.file_name().is_none_or(|name| name.to_string_lossy() != manifest.tarball) {
        return Err(format!("the manifest is for {}, not {}", manifest.tarball, tarball.display()));
    }
    let read = |e: std::io::Error| format!("{}: {e}", tarball.display());
    if tokio::fs::metadata(tarball).await.map_err(read)?.len() != manifest.size_bytes
        || sha256_file(tarball).await.map_err(read)? != manifest.sha256
    {
        return Err(format!("{} isn't the file that was signed", tarball.display()));
    }
    Ok(manifest)
}

#[cfg(test)]
mod tests {
    use ed25519_dalek::{Signer, SigningKey};

    use super::*;

    #[tokio::test]
    async fn only_the_signed_tarball_under_the_right_key_verifies() {
        let dir = tempfile::tempdir().unwrap();
        let tarball = dir.path().join("idleo-distro-1.2.3.tar.gz");
        std::fs::write(&tarball, b"image").unwrap();
        let sha = sha256_file(&tarball).await.unwrap();
        let manifest = format!(
            r#"{{"version":"1.2.3","platform":"linux/amd64","tarball":"idleo-distro-1.2.3.tar.gz","sha256":"{sha}","sizeBytes":5,"packages":[]}}"#
        );
        let key = SigningKey::from_bytes(&[7; 32]);
        let public = key.verifying_key().to_bytes();
        let signature = key.sign(manifest.as_bytes()).to_bytes();
        let check = async |bytes: &str, public: &[u8; 32], path: &Path| {
            verify(bytes.as_bytes(), &signature, public, path).await
        };

        assert_eq!(check(&manifest, &public, &tarball).await.unwrap().version, "1.2.3");

        let other = SigningKey::from_bytes(&[8; 32]).verifying_key().to_bytes();
        assert!(
            check(&manifest, &other, &tarball).await.unwrap_err().contains("doesn't verify"),
            "another key's image"
        );
        let edited = manifest.replace("1.2.3\",\"platform", "1.2.4\",\"platform");
        assert!(check(&edited, &public, &tarball).await.unwrap_err().contains("doesn't verify"));
        let renamed = dir.path().join("idleo-distro-1.2.4.tar.gz");
        std::fs::copy(&tarball, &renamed).unwrap();
        assert!(check(&manifest, &public, &renamed).await.unwrap_err().contains("the manifest is for"));
        std::fs::write(&tarball, b"imagf").unwrap();
        assert!(check(&manifest, &public, &tarball).await.unwrap_err().contains("isn't the file that was signed"));
    }
}
