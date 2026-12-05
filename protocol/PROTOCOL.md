# FlashTransfer MVP Wire Protocol (v1 — Phone → Windows PC)

This document defines the simple, cross-platform protocol used between an **Android Sender** and a **Windows PC Receiver** over a local network.

---

## 1. Ports

| Service | Transport | Default Port | Purpose |
|---|---|---|---|
| Discovery | UDP | `5051` | Advertise Windows PC on LAN & respond to discovery probes |
| File Transfer | TCP | `5050` | Control messages and raw file byte streaming |

---

## 2. Discovery Protocol (UDP `5051`)

### PC Beacon (Broadcast every ~1.5s)
The Windows PC sends a UTF-8 JSON datagram to `255.255.255.255:5051`:

```json
{
  "app": "FlashTransfer",
  "version": 1,
  "type": "BEACON",
  "device_name": "DESKTOP-PC",
  "role": "receiver",
  "tcp_port": 5050
}
```

### Active Discovery Probe (Optional, from Phone)
If UDP broadcasts from the PC are filtered, the Phone may send a probe datagram to `255.255.255.255:5051` (or a specific subnet broadcast):

```json
{
  "app": "FlashTransfer",
  "version": 1,
  "type": "DISCOVER"
}
```

Upon receiving `DISCOVER`, the Windows PC immediately replies directly to the sender's `(ip, port)` with the `BEACON` JSON payload above.

### Manual Fallback
If UDP discovery is blocked by router isolation or firewall rules, the Phone connects directly to `<PC_LOCAL_IP>:<tcp_port>` displayed in the Windows UI.

---

## 3. Control Message Framing (TCP `5050`)

Every JSON control message is framed with a **4-byte unsigned big-endian integer** (`uint32`, network byte order) specifying the byte length of the UTF-8 JSON payload, followed immediately by that JSON payload:

```text
+-------------------+-----------------------------------+
| length (4 bytes)  | UTF-8 JSON payload (length bytes) |
| big-endian uint32 |                                   |
+-------------------+-----------------------------------+
```

Maximum allowed control frame size: `16 MB` (`16 * 1024 * 1024` bytes).

---

## 4. Transfer Session Flow

### Step 1: `OFFER` (Sender → Receiver)
Immediately after connecting via TCP, the Sender sends:

```json
{
  "type": "OFFER",
  "version": 1,
  "sender_name": "Pixel 8",
  "files": [
    {"name": "vacation.mp4", "size": 104857600},
    {"name": "notes.txt", "size": 4096}
  ]
}
```

- `name` is treated as an untrusted filename; the Receiver must sanitize it (strip directories, reject traversal) and auto-rename on collision.
- `size` is the exact uncompressed byte count (`>= 0`).

### Step 2: `ACCEPT` or `REJECT` (Receiver → Sender)
The Receiver prompts the user (or auto-accepts if enabled) and replies:

```json
{"type": "ACCEPT"}
```
or:
```json
{"type": "REJECT", "reason": "Declined by user"}
```

If `REJECT` is sent, both sides close the TCP connection.

### Step 3: File Data + Integrity Check (Repeated for each file in `files`, in order)

1. **Raw Stream (Sender → Receiver):**
   Sender writes **exactly `size` raw bytes** to the TCP socket (recommended chunk size: `256 KB` / `262144` bytes).
   Receiver reads `size` bytes into a temporary `.part` file while computing `SHA-256` incrementally.

2. **`FILE_END` (Sender → Receiver):**
   Immediately after the final byte of the file, Sender sends a framed JSON message:
   ```json
   {
     "type": "FILE_END",
     "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
   }
   ```

3. **`FILE_OK` or `FILE_ERROR` (Receiver → Sender):**
   Receiver compares its streaming `SHA-256` with `FILE_END.sha256`:
   - On match: atomically renames the `.part` file to the final destination filename and sends:
     ```json
     {"type": "FILE_OK", "saved_name": "vacation.mp4"}
     ```
   - On mismatch: deletes the `.part` file and sends:
     ```json
     {"type": "FILE_ERROR", "error": "SHA-256 mismatch"}
     ```
     (Session aborts on error.)

### Step 4: Close
After the final `FILE_OK`, both sides close the TCP connection cleanly.
