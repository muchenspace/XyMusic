#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) enum FullscreenBehavior {
    #[default]
    Show,
    Hide,
}

impl TryFrom<&str> for FullscreenBehavior {
    type Error = String;

    fn try_from(value: &str) -> Result<Self, Self::Error> {
        match value {
            "show" => Ok(Self::Show),
            "hide" => Ok(Self::Hide),
            _ => Err("fullscreen behavior must be 'show' or 'hide'".into()),
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) struct DesktopLyricsState {
    pub(crate) requested_visible: bool,
    pub(crate) locked: bool,
    pub(crate) hidden_by_fullscreen: bool,
    pub(crate) fullscreen_behavior: FullscreenBehavior,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum WindowChange {
    Refresh,
    SetVisible(bool),
    ToggleVisible,
    SetBehavior(FullscreenBehavior),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct WindowSnapshot {
    pub(crate) revision: u64,
    pub(crate) requested_visible: bool,
    pub(crate) visible: bool,
    pub(crate) locked: bool,
    pub(crate) hidden_by_fullscreen: bool,
    pub(crate) fullscreen_behavior: FullscreenBehavior,
}

#[derive(Debug, Default)]
pub(crate) struct DesktopLyricsManagerState {
    desired: DesktopLyricsState,
    applied: Option<DesktopLyricsState>,
    revision: u64,
    applying: bool,
}

fn public_state(state: DesktopLyricsState, revision: u64) -> WindowSnapshot {
    WindowSnapshot {
        revision,
        requested_visible: state.requested_visible,
        visible: state.visible(),
        locked: state.locked,
        hidden_by_fullscreen: state.hidden_by_fullscreen,
        fullscreen_behavior: state.fullscreen_behavior,
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) struct NativeApplyPlan {
    pub(crate) ignore_cursor_events: Option<bool>,
    pub(crate) visible: Option<bool>,
    pub(crate) state_event: Option<WindowSnapshot>,
}

impl NativeApplyPlan {
    fn is_empty(self) -> bool {
        self.ignore_cursor_events.is_none() && self.visible.is_none() && self.state_event.is_none()
    }
}

fn native_apply_plan(
    applied: Option<DesktopLyricsState>,
    desired: DesktopLyricsState,
    revision: u64,
) -> NativeApplyPlan {
    let desired_public = public_state(desired, revision);
    let applied_public = applied.map(|state| public_state(state, revision));

    NativeApplyPlan {
        ignore_cursor_events: match applied {
            Some(previous) if previous.locked == desired.locked => None,
            _ => Some(desired.locked),
        },
        visible: match applied_public {
            Some(previous) if previous.visible == desired_public.visible => None,
            _ => Some(desired_public.visible),
        },
        state_event: if applied_public == Some(desired_public) {
            None
        } else {
            Some(desired_public)
        },
    }
}

impl DesktopLyricsState {
    pub(crate) fn visible(self) -> bool {
        self.requested_visible && !self.hidden_by_fullscreen
    }

    pub(crate) fn with_change(mut self, change: WindowChange) -> Self {
        match change {
            WindowChange::Refresh => {}
            WindowChange::SetVisible(visible) => self.requested_visible = visible,
            WindowChange::ToggleVisible => self.requested_visible = !self.requested_visible,
            WindowChange::SetBehavior(behavior) => self.fullscreen_behavior = behavior,
        }
        if self.fullscreen_behavior == FullscreenBehavior::Show {
            self.hidden_by_fullscreen = false;
        }
        self
    }

    pub(crate) fn sync_fullscreen(&mut self, fullscreen: bool) {
        self.hidden_by_fullscreen =
            fullscreen && self.fullscreen_behavior == FullscreenBehavior::Hide;
    }
}

impl DesktopLyricsManagerState {
    pub(crate) fn desired(&self) -> DesktopLyricsState {
        self.desired
    }

    pub(crate) fn invalidate_applied(&mut self) {
        self.applied = None;
    }

    pub(crate) fn synchronized_snapshot(&self) -> Option<WindowSnapshot> {
        (self.desired.fullscreen_behavior == FullscreenBehavior::Show
            && self.applied == Some(self.desired))
        .then(|| public_state(self.desired, self.revision))
    }

    /// Reentrant events update the desired state while the first caller drains the plans.
    pub(crate) fn request(
        &mut self,
        change: impl FnOnce(&mut DesktopLyricsState),
    ) -> (WindowSnapshot, bool) {
        let mut desired = self.desired;
        change(&mut desired);
        if desired != self.desired {
            self.desired = desired;
            self.revision = self.revision.saturating_add(1);
        }
        let start = !self.applying;
        self.applying = true;
        (public_state(self.desired, self.revision), start)
    }

    pub(crate) fn next_plan(&mut self) -> Option<(DesktopLyricsState, NativeApplyPlan)> {
        let plan = native_apply_plan(self.applied, self.desired, self.revision);
        if plan.is_empty() {
            self.applying = false;
            return None;
        }
        Some((self.desired, plan))
    }

    pub(crate) fn applied(&mut self, state: DesktopLyricsState) {
        self.applied = Some(state);
    }

    pub(crate) fn apply_failed(&mut self) {
        // A native call can fail after earlier parts of the same plan succeeded.
        self.invalidate_applied();
        self.applying = false;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reentrant_changes_are_applied_after_the_outstanding_plan() {
        let mut manager = DesktopLyricsManagerState::default();
        let (first, start) = manager.request(|state| state.requested_visible = true);
        assert!(start);
        let (in_flight, _) = manager.next_plan().unwrap();
        let (second, start) = manager.request(|state| state.locked = true);
        assert!(!start);
        assert_eq!(second.revision, first.revision + 1);
        manager.applied(in_flight);
        let (latest, plan) = manager.next_plan().unwrap();
        assert_eq!(plan.ignore_cursor_events, Some(true));
        assert_eq!(plan.visible, None);
        manager.applied(latest);
        assert!(manager.next_plan().is_none());
        assert_eq!(manager.synchronized_snapshot(), Some(second));
    }

    #[test]
    fn fullscreen_hiding_preserves_requested_visibility() {
        let state = DesktopLyricsState {
            requested_visible: true,
            hidden_by_fullscreen: true,
            fullscreen_behavior: FullscreenBehavior::Hide,
            ..DesktopLyricsState::default()
        };
        let public = public_state(state, 3);
        assert_eq!(public.revision, 3);
        assert!(public.requested_visible);
        assert!(!public.visible);
        assert!(public.hidden_by_fullscreen);
    }

    #[test]
    fn exiting_fullscreen_reveals_the_requested_overlay_without_an_extra_toggle() {
        let mut state = DesktopLyricsState::default()
            .with_change(WindowChange::SetBehavior(FullscreenBehavior::Hide))
            .with_change(WindowChange::ToggleVisible);
        state.sync_fullscreen(true);
        assert!(!state.visible());
        assert!(
            state
                .with_change(WindowChange::SetBehavior(FullscreenBehavior::Show))
                .visible()
        );
        state.sync_fullscreen(false);
        assert!(state.visible());
        assert!(!state.with_change(WindowChange::ToggleVisible).visible());
    }

    #[test]
    fn failed_partial_apply_cannot_suppress_a_retry_or_rollback() {
        let mut manager = DesktopLyricsManagerState::default();
        manager.applied(manager.desired());
        manager.request(|state| state.locked = true);
        assert_eq!(
            manager.next_plan().unwrap().1.ignore_cursor_events,
            Some(true)
        );
        manager.apply_failed();
        assert!(manager.synchronized_snapshot().is_none());
        let (_, start) = manager.request(|state| state.locked = false);
        assert!(start);
        let (_, plan) = manager.next_plan().unwrap();
        assert_eq!(plan.ignore_cursor_events, Some(false));
        assert_eq!(plan.visible, Some(false));
        assert!(plan.state_event.is_some());
    }

    #[test]
    fn fullscreen_behavior_is_strictly_parsed() {
        assert_eq!(
            FullscreenBehavior::try_from("show").unwrap(),
            FullscreenBehavior::Show
        );
        assert_eq!(
            FullscreenBehavior::try_from("hide").unwrap(),
            FullscreenBehavior::Hide
        );
        assert!(FullscreenBehavior::try_from("invalid").is_err());
    }

    #[test]
    fn unchanged_applied_state_schedules_no_native_window_work() {
        let state = DesktopLyricsState {
            requested_visible: true,
            locked: true,
            hidden_by_fullscreen: false,
            fullscreen_behavior: FullscreenBehavior::Show,
        };

        assert_eq!(
            native_apply_plan(Some(state), state, 4),
            NativeApplyPlan::default()
        );
    }

    #[test]
    fn fullscreen_visibility_change_does_not_repeat_cursor_configuration() {
        let applied = DesktopLyricsState {
            requested_visible: true,
            locked: true,
            hidden_by_fullscreen: false,
            fullscreen_behavior: FullscreenBehavior::Hide,
        };
        let desired = DesktopLyricsState {
            hidden_by_fullscreen: true,
            ..applied
        };

        let plan = native_apply_plan(Some(applied), desired, 5);
        assert_eq!(plan.ignore_cursor_events, None);
        assert_eq!(plan.visible, Some(false));
        assert_eq!(plan.state_event, Some(public_state(desired, 5)));
    }
}
