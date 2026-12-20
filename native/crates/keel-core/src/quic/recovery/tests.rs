//! Exercise admission over real TLS connections with precise control of the preface.

use std::net::{Ipv4Addr, SocketAddr};
use std::sync::{
    Arc,
    atomic::{AtomicUsize, Ordering},
};
use std::time::Duration;

use bytes::Bytes;
use quinn::Endpoint;
use tokio::runtime::Handle;
use tokio::time::timeout;

use super::{
    CONFIRM, Link, NEW, RESUME,
    auth::{self, Role, Ticket},
};
use crate::quic::{
    AcceptHandler, CloseReason, ConnectionEvents, FALLBACK_SERVER_NAME, QuicConnection, QuicServer,
    TransportSettings, tls,
};

#[derive(Default)]
struct Counter(AtomicUsize);
struct Echo(Arc<QuicConnection>);

impl AcceptHandler for Counter {
    fn on_accept(&self, handle: Arc<QuicConnection>) -> Option<Arc<dyn ConnectionEvents>> {
        self.0.fetch_add(1, Ordering::Relaxed);
        Some(Arc::new(Echo(handle)))
    }
}

impl ConnectionEvents for Echo {
    fn on_data(&self, data: &[u8]) {
        self.0.send(Bytes::copy_from_slice(data)).unwrap();
    }
    fn on_closed(&self, _: &CloseReason) {}
}

async fn open(endpoint: &Endpoint, server: SocketAddr) -> Link {
    let connection = endpoint
        .connect(server, FALLBACK_SERVER_NAME)
        .unwrap()
        .await
        .unwrap();
    let (send, recv) = connection.open_bi().await.unwrap();
    Link {
        connection,
        send,
        recv,
    }
}

async fn request(link: &mut Link, ticket: &Ticket, generation: u64, corrupt: bool) {
    let binding = auth::binding(&link.connection).unwrap();
    let mut proof = ticket.sign(Role::Request, &binding, generation, 1);
    if corrupt {
        proof[16] ^= 1;
    }
    link.send
        .write_all(&[&[RESUME][..], &ticket.id, &proof].concat())
        .await
        .unwrap();
}

#[tokio::test]
async fn only_a_confirmed_fresh_attempt_can_take_over() {
    timeout(Duration::from_secs(10), async {
        let local = SocketAddr::from((Ipv4Addr::LOCALHOST, 0));
        let settings = TransportSettings::default();
        let counter = Arc::new(Counter::default());
        let server =
            QuicServer::bind(&Handle::current(), local, &settings, counter.clone()).unwrap();
        let addr = server.local_addr();
        let mut endpoint = Endpoint::client(local).unwrap();
        endpoint.set_default_client_config(tls::client_config(&settings).unwrap());
        let mut initial = open(&endpoint, addr).await;
        let ticket = Ticket::issue(&initial.connection).unwrap();
        initial.send.write_all(&[NEW, 11]).await.unwrap();
        let mut echo = [0];
        initial.recv.read_exact(&mut echo).await.unwrap();
        assert_eq!(echo, [11]);

        let mut invalid = open(&endpoint, addr).await;
        request(&mut invalid, &ticket, 9, true).await;
        let mut reply = [0; 48];
        assert!(invalid.recv.read_exact(&mut reply).await.is_err());

        let mut abandoned = open(&endpoint, addr).await;
        request(&mut abandoned, &ticket, 1, false).await;
        abandoned.recv.read_exact(&mut reply).await.unwrap();
        drop(abandoned);

        let mut stale = open(&endpoint, addr).await;
        request(&mut stale, &ticket, 1, false).await;
        assert!(stale.recv.read_exact(&mut reply).await.is_err());

        let mut final_link = open(&endpoint, addr).await;
        request(&mut final_link, &ticket, 2, false).await;
        final_link.recv.read_exact(&mut reply).await.unwrap();
        let binding = auth::binding(&final_link.connection).unwrap();
        assert_eq!(ticket.verify(Role::Reply, &binding, &reply), Some((2, 1)));
        final_link.send.write_all(&[CONFIRM, 22]).await.unwrap();
        final_link.recv.read_exact(&mut echo).await.unwrap();
        assert_eq!(echo, [22]);
        assert_eq!(counter.0.load(Ordering::Relaxed), 1);
    })
    .await
    .unwrap();
}
