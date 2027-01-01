/// Nintendo AGB-015 Wireless Adapter (RFU) emulation over LAN UDP
/// for Pokémon FireRed / LeafGreen / Emerald Union Room & Direct Corner
/// battling and trading between two EveryBoy devices on the same Wi-Fi/hotspot.

use std::collections::VecDeque;
use std::net::{SocketAddr, UdpSocket};
use std::time::{Duration, Instant};

pub const RFU_UDP_PORT: u16 = 55110;
const BEACON_MAGIC: &[u8; 6] = b"EBRFU1";
const PKT_BEACON: u8 = 0x01;
const PKT_JOIN: u8 = 0x02;
const PKT_JOIN_ACK: u8 = 0x03;
const PKT_DATA: u8 = 0x04;
const PKT_BYE: u8 = 0x05;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WirelessMode {
    Off,
    Hosting,
    Client,
}

#[derive(Clone, Debug)]
struct DiscoveredHost {
    addr: SocketAddr,
    game_code: [u8; 4],
    room_id: u16,
    last_seen: Instant,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum RfuPhase {
    Init,
    Command,
    Params,
    AckWait,
    Response,
}

pub struct RfuAdapter {
    pub mode: WirelessMode,
    pub connected: bool,
    pub peer_addr: Option<SocketAddr>,
    pub tx_packets: u64,
    pub rx_packets: u64,
    pub game_code: [u8; 4],

    socket: Option<UdpSocket>,
    discovered: Vec<DiscoveredHost>,
    last_beacon: Instant,

    // Serial 32-bit handshake & command framing
    phase: RfuPhase,
    handshake_step: u8,
    cmd_id: u8,
    params_left: usize,
    params: Vec<u32>,
    response: VecDeque<u32>,
    last_sio_tx: u32,
    pub sio_rx: u32,

    // Adapter logical state
    host_id: u16,
    broadcast_data: [u32; 4],
    rx_game_queue: VecDeque<Vec<u8>>,
    slot_status: u16,
}

impl RfuAdapter {
    pub fn new() -> Self {
        Self {
            mode: WirelessMode::Off,
            connected: false,
            peer_addr: None,
            tx_packets: 0,
            rx_packets: 0,
            game_code: *b"XXXX",
            socket: None,
            discovered: Vec::new(),
            last_beacon: Instant::now() - Duration::from_secs(10),
            phase: RfuPhase::Init,
            handshake_step: 0,
            cmd_id: 0,
            params_left: 0,
            params: Vec::with_capacity(64),
            response: VecDeque::with_capacity(64),
            last_sio_tx: 0,
            sio_rx: 0,
            host_id: 0x0101,
            broadcast_data: [0; 4],
            rx_game_queue: VecDeque::with_capacity(32),
            slot_status: 0,
        }
    }

    pub fn set_game_code(&mut self, code: &str) {
        let mut out = *b"XXXX";
        for (i, b) in code.bytes().take(4).enumerate() {
            out[i] = b;
        }
        self.game_code = out;
    }

    pub fn is_enabled(&self) -> bool {
        self.mode != WirelessMode::Off
    }

    pub fn start_host(&mut self) -> Result<(), String> {
        self.disconnect();
        let sock = UdpSocket::bind(("0.0.0.0", RFU_UDP_PORT))
            .or_else(|_| UdpSocket::bind(("0.0.0.0", 0)))
            .map_err(|e| format!("Failed to open wireless socket: {e}"))?;
        sock.set_nonblocking(true)
            .map_err(|e| format!("Failed to set non-blocking mode: {e}"))?;
        let _ = sock.set_broadcast(true);
        self.socket = Some(sock);
        self.mode = WirelessMode::Hosting;
        self.connected = false;
        self.peer_addr = None;
        self.phase = RfuPhase::Init;
        self.handshake_step = 0;
        self.tx_packets = 0;
        self.rx_packets = 0;
        Ok(())
    }

    pub fn connect_to(&mut self, ip: &str) -> Result<(), String> {
        self.disconnect();
        let target_str = if ip.contains(':') {
            ip.to_string()
        } else {
            format!("{ip}:{RFU_UDP_PORT}")
        };
        let addr: SocketAddr = target_str
            .parse()
            .map_err(|e| format!("Invalid peer IP address '{ip}': {e}"))?;
        let sock = UdpSocket::bind(("0.0.0.0", 0))
            .map_err(|e| format!("Failed to open wireless socket: {e}"))?;
        sock.set_nonblocking(true)
            .map_err(|e| format!("Failed to set non-blocking mode: {e}"))?;
        let _ = sock.set_broadcast(true);

        // Send initial JOIN request
        let mut pkt = [0u8; 13];
        pkt[..6].copy_from_slice(BEACON_MAGIC);
        pkt[6] = PKT_JOIN;
        pkt[7..11].copy_from_slice(&self.game_code);
        pkt[11..13].copy_from_slice(&self.host_id.to_le_bytes());
        let _ = sock.send_to(&pkt, addr);

        self.socket = Some(sock);
        self.mode = WirelessMode::Client;
        self.peer_addr = Some(addr);
        self.connected = false;
        self.phase = RfuPhase::Init;
        self.handshake_step = 0;
        self.tx_packets = 1;
        self.rx_packets = 0;
        Ok(())
    }

    pub fn start_scan(&mut self) -> Result<(), String> {
        if self.socket.is_none() {
            let sock = UdpSocket::bind(("0.0.0.0", RFU_UDP_PORT))
                .or_else(|_| UdpSocket::bind(("0.0.0.0", 0)))
                .map_err(|e| format!("Failed to open scan socket: {e}"))?;
            sock.set_nonblocking(true)
                .map_err(|e| format!("Failed to set non-blocking mode: {e}"))?;
            let _ = sock.set_broadcast(true);
            self.socket = Some(sock);
        }
        self.mode = WirelessMode::Client;
        self.discovered.clear();
        Ok(())
    }

    pub fn discovered_peers_csv(&self) -> String {
        self.discovered
            .iter()
            .map(|h| h.addr.ip().to_string())
            .collect::<Vec<_>>()
            .join(",")
    }

    pub fn status_summary(&self) -> String {
        match self.mode {
            WirelessMode::Off => "OFF".to_string(),
            WirelessMode::Hosting => {
                if let Some(peer) = self.peer_addr {
                    format!("HOST_LINKED:{}:tx={}:rx={}", peer.ip(), self.tx_packets, self.rx_packets)
                } else {
                    "HOST_WAITING".to_string()
                }
            }
            WirelessMode::Client => {
                if self.connected {
                    let ip = self.peer_addr.map(|p| p.ip().to_string()).unwrap_or_default();
                    format!("CLIENT_LINKED:{ip}:tx={}:rx={}", self.tx_packets, self.rx_packets)
                } else if let Some(peer) = self.peer_addr {
                    format!("CONNECTING:{}", peer.ip())
                } else {
                    format!("SCANNING:{}", self.discovered.len())
                }
            }
        }
    }

    pub fn disconnect(&mut self) {
        if let (Some(sock), Some(peer)) = (&self.socket, self.peer_addr) {
            let mut pkt = [0u8; 7];
            pkt[..6].copy_from_slice(BEACON_MAGIC);
            pkt[6] = PKT_BYE;
            let _ = sock.send_to(&pkt, peer);
        }
        self.socket = None;
        self.mode = WirelessMode::Off;
        self.connected = false;
        self.peer_addr = None;
        self.discovered.clear();
        self.rx_game_queue.clear();
        self.response.clear();
        self.slot_status = 0;
        self.phase = RfuPhase::Init;
        self.handshake_step = 0;
    }

    pub fn reset_sio(&mut self) {
        self.phase = RfuPhase::Init;
        self.handshake_step = 0;
        self.params.clear();
        self.response.clear();
        self.sio_rx = 0;
    }

    /// Pumps LAN discovery beacons and incoming UDP packets (called once per frame).
    pub fn poll_network(&mut self) {
        let Some(ref sock) = self.socket else {
            return;
        };

        // Broadcast presence when hosting and not yet paired
        if self.mode == WirelessMode::Hosting && !self.connected
            && self.last_beacon.elapsed() >= Duration::from_millis(650)
        {
            self.last_beacon = Instant::now();
            let mut pkt = [0u8; 13];
            pkt[..6].copy_from_slice(BEACON_MAGIC);
            pkt[6] = PKT_BEACON;
            pkt[7..11].copy_from_slice(&self.game_code);
            pkt[11..13].copy_from_slice(&self.host_id.to_le_bytes());
            let bcast: SocketAddr = SocketAddr::from(([255, 255, 255, 255], RFU_UDP_PORT));
            let _ = sock.send_to(&pkt, bcast);
        }

        // Re-send JOIN periodically until host acknowledges
        if self.mode == WirelessMode::Client && !self.connected {
            if let Some(peer) = self.peer_addr {
                if self.last_beacon.elapsed() >= Duration::from_millis(500) {
                    self.last_beacon = Instant::now();
                    let mut pkt = [0u8; 13];
                    pkt[..6].copy_from_slice(BEACON_MAGIC);
                    pkt[6] = PKT_JOIN;
                    pkt[7..11].copy_from_slice(&self.game_code);
                    pkt[11..13].copy_from_slice(&self.host_id.to_le_bytes());
                    let _ = sock.send_to(&pkt, peer);
                }
            }
        }

        let mut buf = [0u8; 512];
        for _ in 0..16 {
            let Ok((n, from)) = sock.recv_from(&mut buf) else {
                break;
            };
            if n < 7 || &buf[..6] != BEACON_MAGIC {
                continue;
            }
            match buf[6] {
                PKT_BEACON if n >= 13 => {
                    let mut code = [0u8; 4];
                    code.copy_from_slice(&buf[7..11]);
                    let room_id = u16::from_le_bytes([buf[11], buf[12]]);
                    if let Some(existing) = self.discovered.iter_mut().find(|h| h.addr.ip() == from.ip()) {
                        existing.last_seen = Instant::now();
                        existing.game_code = code;
                        existing.room_id = room_id;
                    } else if self.discovered.len() < 8 {
                        self.discovered.push(DiscoveredHost {
                            addr: from,
                            game_code: code,
                            room_id,
                            last_seen: Instant::now(),
                        });
                    }
                }
                PKT_JOIN if self.mode == WirelessMode::Hosting => {
                    self.peer_addr = Some(from);
                    self.connected = true;
                    self.slot_status = 0x0002; // Client connected in slot 1
                    let mut ack = [0u8; 13];
                    ack[..6].copy_from_slice(BEACON_MAGIC);
                    ack[6] = PKT_JOIN_ACK;
                    ack[7..11].copy_from_slice(&self.game_code);
                    ack[11..13].copy_from_slice(&self.host_id.to_le_bytes());
                    let _ = sock.send_to(&ack, from);
                    self.rx_packets += 1;
                    self.tx_packets += 1;
                }
                PKT_JOIN_ACK if self.mode == WirelessMode::Client => {
                    self.peer_addr = Some(from);
                    self.connected = true;
                    self.slot_status = 0x0001; // Connected to host
                    self.rx_packets += 1;
                }
                PKT_DATA if n > 7 => {
                    self.peer_addr = Some(from);
                    self.connected = true;
                    if self.rx_game_queue.len() < 64 {
                        self.rx_game_queue.push_back(buf[7..n].to_vec());
                    }
                    self.rx_packets += 1;
                }
                PKT_BYE => {
                    self.connected = false;
                    self.peer_addr = None;
                    self.slot_status = 0;
                    self.rx_packets += 1;
                }
                _ => {}
            }
        }

        // Expire stale beacons
        self.discovered.retain(|h| h.last_seen.elapsed() < Duration::from_secs(5));
    }

    fn send_udp_data(&mut self, payload: &[u8]) {
        let (Some(sock), Some(peer)) = (&self.socket, self.peer_addr) else {
            return;
        };
        let mut pkt = Vec::with_capacity(7 + payload.len());
        pkt.extend_from_slice(BEACON_MAGIC);
        pkt.push(PKT_DATA);
        pkt.extend_from_slice(payload);
        if sock.send_to(&pkt, peer).is_ok() {
            self.tx_packets += 1;
        }
    }

    /// Processes a single 32-bit normal-mode `SIODATA32` transfer with the RFU adapter.
    pub fn transfer32(&mut self, tx: u32) -> u32 {
        self.last_sio_tx = tx;
        let rx = match self.phase {
            RfuPhase::Init => {
                if tx == 0xB0BB_8001 || tx == 0x0000_0000 {
                    self.handshake_step = 1;
                    0x494E_8001
                } else if tx == 0x8000_0000 {
                    self.phase = RfuPhase::Command;
                    0x8000_0000
                } else if (tx >> 16) == 0x9966 {
                    self.phase = RfuPhase::Command;
                    self.handle_command_header(tx)
                } else {
                    0x8000_0000
                }
            }
            RfuPhase::Command => {
                if (tx >> 16) == 0x9966 {
                    self.handle_command_header(tx)
                } else {
                    0x8000_0000
                }
            }
            RfuPhase::Params => {
                self.params.push(tx);
                if self.params_left > 0 {
                    self.params_left -= 1;
                }
                if self.params_left == 0 {
                    self.execute_command();
                    self.phase = RfuPhase::AckWait;
                }
                0x8000_0000
            }
            RfuPhase::AckWait => {
                if tx == 0x8000_0000 {
                    self.phase = RfuPhase::Response;
                    self.response.pop_front().unwrap_or(0x8000_0000)
                } else {
                    0x8000_0000
                }
            }
            RfuPhase::Response => {
                if let Some(word) = self.response.pop_front() {
                    if self.response.is_empty() {
                        self.phase = RfuPhase::Command;
                    }
                    word
                } else {
                    self.phase = RfuPhase::Command;
                    0x8000_0000
                }
            }
        };
        self.sio_rx = rx;
        rx
    }

    fn handle_command_header(&mut self, header: u32) -> u32 {
        self.params.clear();
        self.cmd_id = (header & 0xFF) as u8;
        self.params_left = ((header >> 8) & 0xFF) as usize;
        if self.params_left == 0 {
            self.execute_command();
            self.phase = RfuPhase::AckWait;
        } else {
            self.phase = RfuPhase::Params;
        }
        0x8000_0000
    }

    fn execute_command(&mut self) {
        self.response.clear();
        let reply_id = self.cmd_id | 0x80;
        match self.cmd_id {
            0x10 | 0x11 | 0x12 | 0x13 | 0x14 | 0x15 | 0x1E | 0x20 | 0x30 | 0x3D => {
                // Reset / Config / Ack / Stop / Disconnect / Timing / Reboot
                if self.cmd_id == 0x20 {
                    self.slot_status = 0;
                }
                self.response.push_back(0x9966_0000 | reply_id as u32);
            }
            0x16 => {
                // SYSTEM_STATUS: report adapter healthy & link state
                self.response.push_back(0x9966_0100 | reply_id as u32);
                self.response.push_back(if self.connected { 0x0000_0002 } else { 0x0000_0000 });
            }
            0x17 => {
                // SLOT_STATUS: bitmask of linked player slots
                self.response.push_back(0x9966_0100 | reply_id as u32);
                self.response.push_back(self.slot_status as u32);
            }
            0x18 => {
                // SET_BROADCAST_DATA (store 4 words)
                for (i, w) in self.params.iter().take(4).enumerate() {
                    self.broadcast_data[i] = *w;
                }
                self.response.push_back(0x9966_0000 | reply_id as u32);
            }
            0x19 | 0x1F => {
                // START_HOST / ACCEPT_CLIENT
                self.response.push_back(0x9966_0100 | reply_id as u32);
                self.response.push_back(if self.connected { 0x0002 } else { 0x0000 });
            }
            0x1A => {
                // GET_CLIENT_LIST
                if self.connected {
                    self.response.push_back(0x9966_0200 | reply_id as u32);
                    self.response.push_back(self.host_id as u32);
                    self.response.push_back(0x0001_0002);
                } else {
                    self.response.push_back(0x9966_0000 | reply_id as u32);
                }
            }
            0x1B => {
                // JOIN / CONNECT
                self.response.push_back(0x9966_0100 | reply_id as u32);
                self.response.push_back(if self.connected { 0x0001 } else { 0x0000 });
            }
            0x1C => {
                // CONNECT_STATUS
                self.response.push_back(0x9966_0100 | reply_id as u32);
                self.response.push_back(if self.connected { 0x0001 } else { 0x0000 });
            }
            0x1D => {
                // BROADCAST_LIST / SCAN
                if !self.discovered.is_empty() {
                    let count = self.discovered.len().min(1);
                    self.response.push_back(0x9966_0000 | ((count as u32 * 2) << 8) | reply_id as u32);
                    for h in self.discovered.iter().take(count) {
                        self.response.push_back(h.room_id as u32);
                        self.response.push_back(u32::from_le_bytes(h.game_code));
                    }
                } else {
                    self.response.push_back(0x9966_0000 | reply_id as u32);
                }
            }
            0x24 | 0x26 | 0x27 => {
                // SEND_DATA / EXCHANGE_DATA: transmit parameter words over UDP
                let mut payload = Vec::with_capacity(self.params.len() * 4);
                for w in &self.params {
                    payload.extend_from_slice(&w.to_le_bytes());
                }
                if !payload.is_empty() {
                    self.send_udp_data(&payload);
                }
                if self.cmd_id == 0x26 {
                    // Return queued incoming peer data if available
                    self.push_rx_response(reply_id);
                } else {
                    self.response.push_back(0x9966_0000 | reply_id as u32);
                }
            }
            0x25 => {
                // RECV_DATA
                self.push_rx_response(reply_id);
            }
            _ => {
                self.response.push_back(0x9966_0000 | reply_id as u32);
            }
        }
    }

    fn push_rx_response(&mut self, reply_id: u8) {
        if let Some(pkt) = self.rx_game_queue.pop_front() {
            let word_count = (pkt.len() + 3) / 4;
            self.response
                .push_back(0x9966_0000 | ((word_count as u32) << 8) | reply_id as u32);
            for chunk in pkt.chunks(4) {
                let mut b = [0u8; 4];
                b[..chunk.len()].copy_from_slice(chunk);
                self.response.push_back(u32::from_le_bytes(b));
            }
        } else {
            self.response.push_back(0x9966_0000 | reply_id as u32);
        }
    }
}
