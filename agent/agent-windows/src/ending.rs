//! Windows about to end the session or sleep. The agent has no window of its own and no console, so Windows tells it
//! nothing: this makes a window that's never shown, on a thread of its own, only to hear.

use std::io;
use std::sync::OnceLock;

use windows::Win32::Foundation::{HANDLE, HINSTANCE, HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::Power::RegisterSuspendResumeNotification;
use windows::Win32::System::Threading::SetProcessShutdownParameters;
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DEVICE_NOTIFY_WINDOW_HANDLE, DefWindowProcW, DispatchMessageW, GetMessageW, MSG, PBT_APMSUSPEND,
    RegisterClassExW, WINDOW_EX_STYLE, WINDOW_STYLE, WM_POWERBROADCAST, WM_QUERYENDSESSION, WNDCLASSEXW,
};
use windows::core::w;

use crate::Ending;

/// Above the programs a person starts (0x280), so the agent hears before the ones its jobs run in are closed.
const SHUTDOWN_LEVEL: u32 = 0x300;

type Heard = Box<dyn Fn(Ending) + Send + Sync>;
static HEARD: OnceLock<Heard> = OnceLock::new();

/// Calls `heard` when Windows is about to restart, shut down or sign out, or to sleep, and holds Windows until it
/// returns. Windows waits about 5 seconds before an ending and about 2 before sleep, then goes anyway.
///
/// # Errors
/// If it's already being watched for, or the window can't be made.
pub fn watch_for_ending(heard: impl Fn(Ending) + Send + Sync + 'static) -> io::Result<()> {
    HEARD.set(Box::new(heard)).map_err(|_| io::Error::other("already watched for"))?;
    let (made, was_made) = std::sync::mpsc::channel();
    std::thread::Builder::new().name("windows-ending".to_owned()).spawn(move || match window() {
        Ok(()) => {
            let _ = made.send(Ok(()));
            let mut message = MSG::default();
            // SAFETY: `message` is a valid, writable MSG, and this thread owns the window the messages are for.
            while unsafe { GetMessageW(&raw mut message, None, 0, 0) }.0 > 0 {
                // SAFETY: the message is the one GetMessageW has just filled in.
                unsafe { DispatchMessageW(&raw const message) };
            }
        }
        Err(error) => {
            let _ = made.send(Err(error));
        }
    })?;
    was_made.recv().map_err(io::Error::other)?
}

fn window() -> io::Result<()> {
    // SAFETY: no name means this program's own module, which outlives the window.
    let module: HINSTANCE = unsafe { GetModuleHandleW(None) }.map_err(io::Error::other)?.into();
    let class = WNDCLASSEXW {
        cbSize: u32::try_from(size_of::<WNDCLASSEXW>()).map_err(io::Error::other)?,
        lpfnWndProc: Some(answer),
        hInstance: module,
        lpszClassName: w!("IdleOEnding"),
        ..Default::default()
    };
    // SAFETY: `class` is filled in as Windows asks, and its name and procedure live as long as the program.
    if unsafe { RegisterClassExW(&raw const class) } == 0 {
        return Err(io::Error::last_os_error());
    }
    // A top-level window, never shown: a message-only one isn't sent what every program is told.
    // SAFETY: the class was just registered, and every pointer is null or a constant string.
    let window = unsafe {
        CreateWindowExW(
            WINDOW_EX_STYLE::default(),
            w!("IdleOEnding"),
            w!("IdleO"),
            WINDOW_STYLE::default(),
            0,
            0,
            0,
            0,
            None,
            None,
            Some(module),
            None,
        )
    }
    .map_err(io::Error::other)?;
    // SAFETY: the window was just made and lives as long as this thread; the flag says the handle is a window's.
    unsafe { RegisterSuspendResumeNotification(HANDLE(window.0), DEVICE_NOTIFY_WINDOW_HANDLE) }
        .map_err(io::Error::other)?;
    // SAFETY: takes no pointers. A refusal only leaves the order as it was.
    unsafe {
        let _ = SetProcessShutdownParameters(SHUTDOWN_LEVEL, 0);
    }
    Ok(())
}

/// The window's procedure: it answers what it hears, never refuses an ending, and leaves the rest to Windows.
unsafe extern "system" fn answer(window: HWND, message: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    let ending = match message {
        WM_QUERYENDSESSION => Some(Ending::Session),
        WM_POWERBROADCAST if wparam.0 == PBT_APMSUSPEND as usize => Some(Ending::Sleep),
        _ => None,
    };
    if let (Some(ending), Some(heard)) = (ending, HEARD.get()) {
        heard(ending);
        return LRESULT(1);
    }
    // SAFETY: the arguments are the ones Windows just called this procedure with.
    unsafe { DefWindowProcW(window, message, wparam, lparam) }
}
