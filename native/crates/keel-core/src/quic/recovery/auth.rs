//! Bind both byte offsets to the original session and the replacement TLS channel.
//! No bearer token or key material is sent on either stream.

use quinn::Connection;
use ring::hmac;

pub(super) type Id = [u8; 16];
pub(super) type Proof = [u8; 48];
pub(super) type Binding = [u8; 32];

#[derive(Clone, Copy)]
pub(super) enum Role {
    Request = 1,
    Reply = 2,
}

pub(super) struct Ticket {
    pub id: Id,
    key: hmac::Key,
}

fn export<const N: usize>(connection: &Connection, label: &[u8]) -> Option<[u8; N]> {
    let mut output = [0; N];
    connection
        .export_keying_material(&mut output, label, b"")
        .ok()?;
    Some(output)
}

pub(super) fn binding(connection: &Connection) -> Option<Binding> {
    export(connection, b"EXPORTER-Keel-v4-replacement")
}

impl Ticket {
    pub(super) fn issue(connection: &Connection) -> Option<Self> {
        let id = export(connection, b"EXPORTER-Keel-v4-session-id")?;
        let secret = export::<32>(connection, b"EXPORTER-Keel-v4-session-key")?;
        Some(Self {
            id,
            key: hmac::Key::new(hmac::HMAC_SHA256, &secret),
        })
    }

    pub(super) fn sign(
        &self,
        role: Role,
        binding: &Binding,
        generation: u64,
        received: u64,
    ) -> Proof {
        let mut proof = [0; 48];
        proof[..8].copy_from_slice(&generation.to_be_bytes());
        proof[8..16].copy_from_slice(&received.to_be_bytes());
        let tag = hmac::sign(&self.key, &message(role, binding, &proof));
        proof[16..].copy_from_slice(tag.as_ref());
        proof
    }

    pub(super) fn verify(
        &self,
        role: Role,
        binding: &Binding,
        proof: &Proof,
    ) -> Option<(u64, u64)> {
        hmac::verify(&self.key, &message(role, binding, proof), &proof[16..]).ok()?;
        Some((
            u64::from_be_bytes(proof[..8].try_into().ok()?),
            u64::from_be_bytes(proof[8..16].try_into().ok()?),
        ))
    }
}

fn message(role: Role, binding: &Binding, proof: &Proof) -> [u8; 49] {
    let mut bytes = [0; 49];
    bytes[0] = role as u8;
    bytes[1..33].copy_from_slice(binding);
    bytes[33..].copy_from_slice(&proof[..16]);
    bytes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn proof_is_bound_to_role_path_and_offsets() {
        let ticket = Ticket {
            id: [0; 16],
            key: hmac::Key::new(hmac::HMAC_SHA256, &[7; 32]),
        };
        let mut proof = ticket.sign(Role::Request, &[1; 32], 2, 999);
        assert_eq!(
            ticket.verify(Role::Request, &[1; 32], &proof),
            Some((2, 999))
        );
        assert!(ticket.verify(Role::Reply, &[1; 32], &proof).is_none());
        assert!(ticket.verify(Role::Request, &[2; 32], &proof).is_none());
        proof[15] ^= 1;
        assert!(ticket.verify(Role::Request, &[1; 32], &proof).is_none());
    }
}
