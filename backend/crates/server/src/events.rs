//! In-process SSE fan-out (TASK-017).
//!
//! Four event types cross the wire: `TASK_CHECKED`, `DUO_COMPLETED`,
//! `PARTNER_NUDGE`, `REWARD_REDEEMED`.
//!
//! This is a single-node `tokio::sync::broadcast`. It is deliberately not Redis:
//! the plan's gate is "cross-device update under 2 seconds", which one node
//! satisfies, and a Redis pub/sub layer only earns its keep once the API is
//! horizontally scaled. The `EventBus` trait boundary is what makes that a
//! swap-later rather than a rewrite.
//!
//! A slow consumer that cannot keep up gets `Lagged(n)` and its stream is reset,
//! rather than the send blocking the producer's transaction.

use serde::Serialize;
use tokio::sync::broadcast;
use uuid::Uuid;

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "type", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ServerEvent {
    TaskChecked {
        couple_id: Uuid,
        instance_id: Uuid,
        user_id: Uuid,
        #[serde(skip_serializing_if = "Option::is_none")]
        status: Option<String>,
    },
    DuoCompleted {
        couple_id: Uuid,
        instance_id: Uuid,
        points_awarded_each: i32,
    },
    PartnerNudge {
        couple_id: Uuid,
        instance_id: Uuid,
        nudged_by: Uuid,
        #[serde(skip_serializing_if = "Option::is_none")]
        message: Option<String>,
    },
    RewardRedeemed {
        couple_id: Uuid,
        redemption_id: Uuid,
        reward_id: Uuid,
        redeemed_by: Uuid,
        cost_points: i32,
    },
}

impl ServerEvent {
    /// The couple a notification is scoped to. Only members of that couple receive it.
    pub fn couple_id(&self) -> Uuid {
        match self {
            Self::TaskChecked { couple_id, .. }
            | Self::DuoCompleted { couple_id, .. }
            | Self::PartnerNudge { couple_id, .. }
            | Self::RewardRedeemed { couple_id, .. } => *couple_id,
        }
    }

    pub fn name(&self) -> &'static str {
        match self {
            Self::TaskChecked { .. } => "TASK_CHECKED",
            Self::DuoCompleted { .. } => "DUO_COMPLETED",
            Self::PartnerNudge { .. } => "PARTNER_NUDGE",
            Self::RewardRedeemed { .. } => "REWARD_REDEEMED",
        }
    }
}

const CHANNEL_CAPACITY: usize = 256;

#[derive(Clone)]
pub struct EventBus {
    tx: broadcast::Sender<ServerEvent>,
}

impl EventBus {
    pub fn new() -> Self {
        let (tx, _) = broadcast::channel(CHANNEL_CAPACITY);
        Self { tx }
    }

    pub fn subscribe(&self) -> broadcast::Receiver<ServerEvent> {
        self.tx.subscribe()
    }

    /// Fire and forget. A send error only means "no subscribers", which is the
    /// normal case and not worth a log line at trace level.
    pub fn publish(&self, event: ServerEvent) {
        let _ = self.tx.send(event);
    }

    pub fn subscriber_count(&self) -> usize {
        self.tx.receiver_count()
    }
}

impl Default for EventBus {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_published_event_reaches_a_subscriber() {
        let bus = EventBus::new();
        let mut rx = bus.subscribe();
        bus.publish(ServerEvent::TaskChecked {
            couple_id: Uuid::now_v7(),
            instance_id: Uuid::now_v7(),
            user_id: Uuid::now_v7(),
            status: Some("COMPLETED".into()),
        });
        let ev = rx.try_recv().expect("delivered");
        assert_eq!(ev.name(), "TASK_CHECKED");
    }

    #[test]
    fn publishing_with_no_subscribers_is_not_an_error() {
        let bus = EventBus::new();
        bus.publish(ServerEvent::PartnerNudge {
            couple_id: Uuid::now_v7(),
            instance_id: Uuid::now_v7(),
            nudged_by: Uuid::now_v7(),
            message: None,
        });
        assert_eq!(bus.subscriber_count(), 0);
    }

    #[test]
    fn a_slow_consumer_is_lagged_rather_than_blocking_the_producer() {
        let bus = EventBus::new();
        let mut rx = bus.subscribe();
        for _ in 0..(CHANNEL_CAPACITY + 10) {
            bus.publish(ServerEvent::TaskChecked {
                couple_id: Uuid::now_v7(),
                instance_id: Uuid::now_v7(),
                user_id: Uuid::now_v7(),
                status: None,
            });
        }
        // The producer never blocked, and the receiver reports it fell behind.
        assert!(matches!(rx.try_recv(), Err(broadcast::error::TryRecvError::Lagged(_))));
    }

    #[test]
    fn each_event_knows_its_couple_and_name() {
        let c = Uuid::now_v7();
        let i = Uuid::now_v7();
        let u = Uuid::now_v7();
        let cases = [
            ServerEvent::TaskChecked { couple_id: c, instance_id: i, user_id: u, status: None },
            ServerEvent::DuoCompleted { couple_id: c, instance_id: i, points_awarded_each: 15 },
            ServerEvent::PartnerNudge { couple_id: c, instance_id: i, nudged_by: u, message: None },
            ServerEvent::RewardRedeemed { couple_id: c, redemption_id: i, reward_id: u, redeemed_by: u, cost_points: 10 },
        ];
        for ev in &cases {
            assert_eq!(ev.couple_id(), c);
            assert!(!ev.name().is_empty());
        }
    }

    #[test]
    fn events_serialize_with_a_screaming_snake_type_tag() {
        let ev = ServerEvent::DuoCompleted { couple_id: Uuid::now_v7(), instance_id: Uuid::now_v7(), points_awarded_each: 15 };
        let json = serde_json::to_value(&ev).unwrap();
        assert_eq!(json["type"], "DUO_COMPLETED");
        assert_eq!(json["points_awarded_each"], 15);
    }
}
