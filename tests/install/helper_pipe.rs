// SPDX-License-Identifier: MPL-2.0
//! M-Flasher's helper on a pipe, its flash a file: m-bootloader's own MIDI protocol (its rust/src/midi_update.rs, MIT, Copyright
//! (c) 2026 Julius Vitkauskas, compiled as it is, and not in this repository), for the companion app's full backup
//! (clients/shared/src/androidHostTest/.../RealFullBackupTest.kt, which copies what it needs of that beside this file).
//!
//!   rustc --edition 2024 -O -A warnings helper_pipe.rs -o helper
//!   helper FLASH KIND UNIT [CUT]
//!
//! KIND 2 is the helper and 1 the bootloader's MIDI mode, UNIT the 16 digits of its unit ID. CUT: the power goes at that one of
//! its erases and writes, half done. It ends as the FM-1 restarts, with 0 when it was asked to or an install is finished.
#![allow(dead_code)]
use std::fs::{File, OpenOptions};
use std::io::{Read, Write};
use std::os::unix::fs::FileExt;
use std::sync::mpsc::{Receiver, RecvTimeoutError, channel};
use std::time::Duration;

mod formats;
mod midi_update;

// What those two need of their crate (rust/src/lib.rs, hw.rs)
#[repr(transparent)]
pub struct Global<T>(core::cell::UnsafeCell<T>);
unsafe impl<T> Sync for Global<T> {}
impl<T> Global<T> {
    pub const fn new(value: T) -> Self {
        Global(core::cell::UnsafeCell::new(value))
    }
    #[allow(clippy::mut_from_ref)]
    pub unsafe fn get(&self) -> &mut T {
        unsafe { &mut *self.0.get() }
    }
}
impl<T: Copy> Global<T> {
    pub fn read(&self) -> T {
        unsafe { *self.0.get() }
    }
    pub fn set(&self, value: T) {
        unsafe { *self.0.get() = value }
    }
}
pub mod hw {
    #[derive(Clone, Copy, PartialEq)]
    pub struct Text(pub &'static str);
    impl Text {
        pub fn as_bytes(self) -> &'static [u8] {
            self.0.as_bytes()
        }
    }
}

use midi_update::{Host, Outcome, SECTOR, Unit, mu_rx};

struct Cable {
    from: Receiver<u8>,
    flash: File,
    kind: u8,
    uid: [u8; 8],
    cut: u64,
    operations: u64,
}
static CABLE: Global<Option<Cable>> = Global::new(None);

fn cable() -> &'static mut Cable {
    unsafe { CABLE.get() }.as_mut().unwrap()
}

/// True at the operation the power goes at: the half of it is done then.
fn is_cut() -> bool {
    let c = cable();
    c.operations += 1;
    c.operations == c.cut
}

struct Pipe;
impl Host for Pipe {
    fn send(message: &[u8]) {
        let mut out = std::io::stdout().lock();
        if out.write_all(message).and_then(|_| out.flush()).is_err() {
            std::process::exit(4);
        }
    }
    /// About a millisecond on the unit: no wait here while bytes come.
    fn idle() {
        let from = &cable().from;
        match from.recv_timeout(Duration::from_millis(1)) {
            Ok(b) => {
                mu_rx(b);
                while let Ok(b) = from.try_recv() {
                    mu_rx(b);
                }
            }
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => std::process::exit(3),
        }
    }
    fn cancel() -> bool {
        false
    }
    fn read(address: u32, out: &mut [u8]) -> bool {
        cable().flash.read_exact_at(out, address as u64).is_ok()
    }
    fn erase(address: u32) -> bool {
        let cut = is_cut();
        let n = if cut { SECTOR / 2 } else { SECTOR };
        cable().flash.write_all_at(&vec![0xff; n], address as u64).unwrap();
        if cut {
            std::process::exit(9);
        }
        true
    }
    fn program(address: u32, data: &[u8]) -> bool {
        let cut = is_cut();
        let mut now = vec![0; if cut { data.len() / 2 } else { data.len() }];
        cable().flash.read_exact_at(&mut now, address as u64).unwrap();
        // (a write only clears bits)
        for (a, b) in now.iter_mut().zip(data) {
            *a &= b;
        }
        cable().flash.write_all_at(&now, address as u64).unwrap();
        if cut {
            std::process::exit(9);
        }
        true
    }
    fn progress(_writing: bool, _percent: u32) {}
    fn unit_info() -> Unit {
        let c = cable();
        Unit {
            jedec: 0x856014,
            capacity: c.flash.metadata().unwrap().len() as u32,
            uid: c.uid,
            kind: c.kind,
            version: hw::Text("3.1"),
        }
    }
    fn start_app() {}
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let flash = OpenOptions::new().read(true).write(true).open(&args[1]).unwrap();
    let kind = args[2].parse().unwrap();
    let uid = u64::from_str_radix(&args[3], 16).unwrap().to_be_bytes();
    let cut = args.get(4).map_or(0, |n| n.parse().unwrap());
    let (to, from) = channel();
    std::thread::spawn(move || {
        let mut part = [0; 4096];
        let mut stdin = std::io::stdin().lock();
        while let Ok(n @ 1..) = stdin.read(&mut part) {
            for &b in &part[..n] {
                if to.send(b).is_err() {
                    return;
                }
            }
        }
    });
    unsafe { *CABLE.get() = Some(Cable { from, flash, kind, uid, cut, operations: 0 }) };
    let mut sector = [0; SECTOR];
    let mut stays = false;
    loop {
        let mut written = false;
        let r = unsafe { midi_update::run::<Pipe>(0x980f, &mut sector, &mut written) };
        stays |= written;
        eprintln!("{} operations, {}", cable().operations, if written { "written" } else { "nothing written" });
        match r {
            Outcome::Done | Outcome::Restart => std::process::exit(0),
            Outcome::Download => std::process::exit(5),
            _ => {}
        }
    }
}
