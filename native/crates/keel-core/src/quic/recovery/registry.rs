//! Per-listener routing. Only an authenticated request can enter a session's mailbox.

use std::collections::HashMap;
use std::sync::{Arc, Mutex, Weak};
use tokio::sync::mpsc;

use super::auth::{self, Id, Role, Ticket};
use super::stream::Link;

#[derive(Default)]
pub(in crate::quic) struct Registry(Mutex<HashMap<Id, Entry>>);

struct Entry {
    ticket: Arc<Ticket>,
    generation: u64,
    sender: mpsc::Sender<Replacement>,
}

pub(super) struct Registration {
    owner: Weak<Registry>,
    pub ticket: Arc<Ticket>,
    pub inbox: mpsc::Receiver<Replacement>,
}

pub(super) struct Replacement {
    pub link: Link,
    pub generation: u64,
    pub offset: u64,
    pub binding: auth::Binding,
}

impl Registry {
    /// Wake suspended sessions even if an unrelated admission task still
    /// holds a reference to the registry while the endpoint shuts down.
    pub(in crate::quic) fn shutdown(&self) {
        self.0.lock().expect("session registry").clear();
    }

    pub(super) fn register(self: &Arc<Self>, ticket: Ticket) -> Registration {
        let (sender, inbox) = mpsc::channel(1);
        let ticket = Arc::new(ticket);
        self.0.lock().expect("session registry").insert(
            ticket.id,
            Entry {
                ticket: ticket.clone(),
                generation: 0,
                sender,
            },
        );
        Registration {
            owner: Arc::downgrade(self),
            ticket,
            inbox,
        }
    }

    pub(super) fn route(&self, link: Link, id: Id, proof: &auth::Proof) -> Option<()> {
        let binding = auth::binding(&link.connection)?;
        let mut entries = self.0.lock().expect("session registry");
        let entry = entries.get_mut(&id)?;
        let (generation, offset) = entry.ticket.verify(Role::Request, &binding, proof)?;
        if generation <= entry.generation {
            return None;
        }
        entry
            .sender
            .try_send(Replacement {
                link,
                generation,
                offset,
                binding,
            })
            .ok()?;
        entry.generation = generation;
        Some(())
    }
}

impl Drop for Registration {
    fn drop(&mut self) {
        if let Some(owner) = self.owner.upgrade() {
            owner
                .0
                .lock()
                .expect("session registry")
                .remove(&self.ticket.id);
        }
    }
}
