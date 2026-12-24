//! State machine deterministik dan akumulator timestamp Pause/Resume untuk sesi rekaman.
//! Tidak dipanggil per-frame video — hanya dipanggil pada transisi status dan sinkronisasi UI.

use crate::error::CoreErrorCode;

#[repr(i32)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SessionState {
    Idle = 0,
    Preparing = 1,
    Countdown = 2,
    Recording = 3,
    Paused = 4,
    Stopping = 5,
    Error = 6,
}

impl SessionState {
    pub fn from_i32(value: i32) -> Option<Self> {
        match value {
            0 => Some(Self::Idle),
            1 => Some(Self::Preparing),
            2 => Some(Self::Countdown),
            3 => Some(Self::Recording),
            4 => Some(Self::Paused),
            5 => Some(Self::Stopping),
            6 => Some(Self::Error),
            _ => None,
        }
    }

    pub fn can_transition_to(self, next: Self) -> bool {
        if self == next {
            return true;
        }
        matches!(
            (self, next),
            (Self::Idle, Self::Preparing)
                | (Self::Idle, Self::Countdown)
                | (Self::Preparing, Self::Countdown)
                | (Self::Preparing, Self::Recording)
                | (Self::Preparing, Self::Stopping)
                | (Self::Preparing, Self::Error)
                | (Self::Preparing, Self::Idle)
                | (Self::Countdown, Self::Recording)
                | (Self::Countdown, Self::Idle)
                | (Self::Countdown, Self::Stopping)
                | (Self::Countdown, Self::Error)
                | (Self::Recording, Self::Paused)
                | (Self::Recording, Self::Stopping)
                | (Self::Recording, Self::Error)
                | (Self::Paused, Self::Recording)
                | (Self::Paused, Self::Stopping)
                | (Self::Paused, Self::Error)
                | (Self::Stopping, Self::Idle)
                | (Self::Stopping, Self::Error)
                | (Self::Error, Self::Idle)
                | (Self::Error, Self::Stopping)
        )
    }
}

#[derive(Debug)]
pub struct Session {
    state: SessionState,
    session_start_ns: i64,
    pause_started_ns: Option<i64>,
    total_paused_ns: i64,
}

impl Default for Session {
    fn default() -> Self {
        Self::new()
    }
}

impl Session {
    pub fn new() -> Self {
        Self {
            state: SessionState::Idle,
            session_start_ns: 0,
            pause_started_ns: None,
            total_paused_ns: 0,
        }
    }

    pub fn state(&self) -> SessionState {
        self.state
    }

    pub fn transition_to(&mut self, next: SessionState) -> CoreErrorCode {
        if !self.state.can_transition_to(next) {
            return CoreErrorCode::InvalidStateTransition;
        }
        self.state = next;
        if next == SessionState::Idle {
            self.pause_started_ns = None;
            self.total_paused_ns = 0;
            self.session_start_ns = 0;
        }
        CoreErrorCode::Ok
    }

    pub fn reset_clock(&mut self, start_ns: i64) {
        self.session_start_ns = start_ns;
        self.pause_started_ns = None;
        self.total_paused_ns = 0;
    }

    pub fn record_pause(&mut self, now_ns: i64) -> bool {
        if self.state != SessionState::Recording || self.pause_started_ns.is_some() {
            return false;
        }
        self.pause_started_ns = Some(now_ns);
        self.state = SessionState::Paused;
        true
    }

    pub fn record_resume(&mut self, now_ns: i64) -> bool {
        if self.state != SessionState::Paused {
            return false;
        }
        if let Some(started) = self.pause_started_ns.take() {
            let delta = now_ns.saturating_sub(started).max(0);
            self.total_paused_ns = self.total_paused_ns.saturating_add(delta);
        }
        self.state = SessionState::Recording;
        true
    }

    /// Total durasi jeda dalam mikrodetik untuk dikurangkan dari PTS video/audio.
    pub fn total_paused_us(&self) -> i64 {
        self.total_paused_ns / 1_000
    }

    /// Durasi aktif rekaman (tanpa jeda) dalam milidetik.
    pub fn effective_duration_ms(&self, now_ns: i64) -> i64 {
        if self.session_start_ns <= 0 {
            return 0;
        }
        let reference_ns = self.pause_started_ns.unwrap_or(now_ns);
        let elapsed_ns = reference_ns
            .saturating_sub(self.session_start_ns)
            .saturating_sub(self.total_paused_ns)
            .max(0);
        elapsed_ns / 1_000_000
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn enforces_valid_lifecycle_and_pause_clock() {
        let mut s = Session::new();
        assert_eq!(s.transition_to(SessionState::Preparing), CoreErrorCode::Ok);
        assert_eq!(s.transition_to(SessionState::Recording), CoreErrorCode::Ok);
        s.reset_clock(1_000_000_000);

        // 2 detik merekam
        assert_eq!(s.effective_duration_ms(3_000_000_000), 2_000);

        // Jeda selama 5 detik
        assert!(s.record_pause(3_000_000_000));
        assert_eq!(s.state(), SessionState::Paused);
        assert_eq!(s.effective_duration_ms(8_000_000_000), 2_000);

        // Lanjut 3 detik lagi
        assert!(s.record_resume(8_000_000_000));
        assert_eq!(s.total_paused_us(), 5_000_000);
        assert_eq!(s.effective_duration_ms(11_000_000_000), 5_000);

        assert_eq!(s.transition_to(SessionState::Stopping), CoreErrorCode::Ok);
        assert_eq!(s.transition_to(SessionState::Idle), CoreErrorCode::Ok);
        assert_eq!(s.total_paused_us(), 0);
    }

    #[test]
    fn rejects_invalid_idle_to_paused() {
        let mut s = Session::new();
        assert_eq!(
            s.transition_to(SessionState::Paused),
            CoreErrorCode::InvalidStateTransition
        );
    }
}
