//! Who signed a program, as Windows itself judges it (`WinVerifyTrust`, Authenticode): the whole chain to a root Windows
//! trusts, and no certificate of it revoked.

use std::io;
use std::os::windows::ffi::OsStrExt;
use std::path::Path;

use windows::Win32::Foundation::{HWND, TRUST_E_NOSIGNATURE};
use windows::Win32::Security::Cryptography::{CERT_NAME_SIMPLE_DISPLAY_TYPE, CMSG_SIGNER_INFO, CertGetNameStringW};
use windows::Win32::Security::WinTrust::{
    WINTRUST_ACTION_GENERIC_VERIFY_V2, WINTRUST_DATA, WINTRUST_DATA_0, WINTRUST_FILE_INFO, WTD_CHOICE_FILE,
    WTD_REVOCATION_CHECK_CHAIN_EXCLUDE_ROOT, WTD_REVOKE_WHOLECHAIN, WTD_STATEACTION_CLOSE, WTD_STATEACTION_VERIFY,
    WTD_UI_NONE, WTHelperGetProvSignerFromChain, WTHelperProvDataFromStateData, WinVerifyTrust,
};
use windows::core::PCWSTR;

/// A signature Windows trusts.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Signature {
    /// The name on the certificate, as Windows shows it.
    pub publisher: String,
    /// Countersigned by a timestamp server.
    pub timestamped: bool,
}

/// The signature inside `program`; `None` if it has none. A catalog signature (as Windows' own files have) isn't one.
///
/// # Errors
/// If the file is signed and Windows doesn't trust it, or can't be read.
pub fn signature(program: &Path) -> io::Result<Option<Signature>> {
    if !program.is_file() {
        return Err(io::Error::new(io::ErrorKind::NotFound, "there is no such program"));
    }
    let path: Vec<u16> = program.as_os_str().encode_wide().chain(Some(0)).collect();
    let mut file = WINTRUST_FILE_INFO {
        cbStruct: u32::try_from(size_of::<WINTRUST_FILE_INFO>()).unwrap_or(u32::MAX),
        pcwszFilePath: PCWSTR(path.as_ptr()),
        ..Default::default()
    };
    let mut data = WINTRUST_DATA {
        cbStruct: u32::try_from(size_of::<WINTRUST_DATA>()).unwrap_or(u32::MAX),
        dwUIChoice: WTD_UI_NONE,
        fdwRevocationChecks: WTD_REVOKE_WHOLECHAIN,
        dwProvFlags: WTD_REVOCATION_CHECK_CHAIN_EXCLUDE_ROOT,
        dwUnionChoice: WTD_CHOICE_FILE,
        dwStateAction: WTD_STATEACTION_VERIFY,
        Anonymous: WINTRUST_DATA_0 { pFile: &raw mut file },
        ..Default::default()
    };
    let mut action = WINTRUST_ACTION_GENERIC_VERIFY_V2;
    // SAFETY: `data` and what it points to (`file`, `path`) live until the closing call below, and are only Windows' to
    // write in between. No window is given and no dialog asked for.
    let status = unsafe { WinVerifyTrust(HWND::default(), &raw mut action, (&raw mut data).cast()) };
    // SAFETY: the state is what the call above left, and is closed below; what it points to is read only before that.
    let found = if status == 0 { unsafe { signer(&data) } } else { None };
    data.dwStateAction = WTD_STATEACTION_CLOSE;
    // SAFETY: the same structures, to free what verifying allocated.
    unsafe { WinVerifyTrust(HWND::default(), &raw mut action, (&raw mut data).cast()) };
    if status == 0 {
        return found.map(Some).ok_or_else(|| io::Error::other("Windows trusts it but names no signer"));
    }
    if status == TRUST_E_NOSIGNATURE.0 {
        return Ok(None);
    }
    Err(io::Error::other(format!("Windows doesn't trust its signature (0x{status:08X})")))
}

/// The first signer's name and whether it was countersigned.
///
/// # Safety
/// `data` must be a successful verification's, not yet closed.
unsafe fn signer(data: &WINTRUST_DATA) -> Option<Signature> {
    // SAFETY: the caller's state handle is open, so these pointers are Windows' own and valid until it is closed.
    unsafe {
        let provider = WTHelperProvDataFromStateData(data.hWVTStateData);
        if provider.is_null() {
            return None;
        }
        let signer = WTHelperGetProvSignerFromChain(provider, 0, false, 0);
        let signer = signer.as_ref()?;
        if signer.csCertChain == 0 {
            return None;
        }
        let certificate = signer.pasCertChain.as_ref()?.pCert;
        let mut name = [0u16; 256];
        let length = CertGetNameStringW(certificate, CERT_NAME_SIMPLE_DISPLAY_TYPE, 0, None, Some(&mut name));
        // The length counts the closing zero; one is an empty name.
        if length <= 1 {
            return None;
        }
        Some(Signature {
            publisher: String::from_utf16_lossy(&name[..length as usize - 1]),
            timestamped: signer.csCounterSigners > 0 || signer.psSigner.as_ref().is_some_and(|info| stamped(info)),
        })
    }
}

/// Whether the signer carries a timestamp of either kind: RFC 3161 (as our releases do) or the older countersignature.
///
/// # Safety
/// `info` must be a signer Windows filled in, with its attributes still allocated.
unsafe fn stamped(info: &CMSG_SIGNER_INFO) -> bool {
    const RFC3161: &[u8] = b"1.3.6.1.4.1.311.3.3.1";
    const COUNTERSIGNATURE: &[u8] = b"1.2.840.113549.1.9.6";
    let attributes = info.UnauthAttrs;
    if attributes.rgAttr.is_null() {
        return false;
    }
    // SAFETY: Windows says how many attributes there are, each naming itself with a string that ends in zero.
    unsafe {
        std::slice::from_raw_parts(attributes.rgAttr, attributes.cAttr as usize).iter().any(|attribute| {
            let name = attribute.pszObjId;
            !name.is_null() && [RFC3161, COUNTERSIGNATURE].contains(&name.as_bytes())
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// On Windows CI, with a program signed there by a certificate made for the run (`.github/workflows/agent.yml`).
    #[test]
    #[ignore = "needs IDLEO_SIGNED_PROGRAM and IDLEO_SIGNED_BY"]
    fn windows_tells_who_signed_a_program_and_that_it_was_changed() {
        let program = std::path::PathBuf::from(std::env::var_os("IDLEO_SIGNED_PROGRAM").expect("the signed program"));
        let publisher = std::env::var("IDLEO_SIGNED_BY").expect("its publisher");
        assert_eq!(signature(&program).unwrap(), Some(Signature { publisher, timestamped: true }));

        let folder = tempfile::tempdir().unwrap();
        let changed = folder.path().join("changed.exe");
        let mut bytes = std::fs::read(&program).unwrap();
        bytes[1500] ^= 0xff;
        std::fs::write(&changed, bytes).unwrap();
        assert!(signature(&changed).is_err(), "a changed program isn't trusted");

        let unsigned = std::env::current_exe().unwrap();
        assert_eq!(signature(&unsigned).unwrap(), None);
    }
}
