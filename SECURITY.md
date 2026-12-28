# Security Policy

## Supported Versions

| Version | Supported   |
| ------- | ----------- |
| 2.3.x   | Supported   |
| 2.2.x   | Supported   |
| 2.1.x   | Supported   |
| 2.0.x   | Supported   |
| < 2.0   | Unsupported |

---

## Threat Model & Security Architecture

VeilFrame is designed around strict defense-in-depth principles:
1. **Local media processing.** Android media transformations and analysis run on the device. Update checks and optional model downloads use network connections. The HTML viewer and HTML to PDF start offline. Allowing Internet for a document lets page scripts make external HTTPS requests. This can expose page content or data from selected resources to remote hosts. Leave Internet off for sensitive files and disable JavaScript for untrusted documents.
2. **Read-Only Auditor Trust Boundary:** The transformation engine (`pipeline.py`, `encoder.py`) is decoupled from the independent read-only validator (`validator.py`). The validator cannot alter the processed output, and the transformer cannot falsify validation metrics.
3. **Dual-Mode Cryptographic Signing:**
   - **Ephemeral Mode (Default):** Ed25519 signing keys are generated fresh in RAM for each export audit. Private keys are never serialized to disk, saved in logs, or embedded in manifests.
   - **Persistent Signer Mode:** Supports loading external PKCS#8 Ed25519 private keys for organizational identity and continuous audit provenance, with strict memory protection and pinned public key fingerprints.
4. **Pinned Public Key Fingerprinting:** Public keys are fingerprinted via SHA-256 over raw 32-byte Ed25519 public key bytes (`SHA256:...`) and SubjectPublicKeyInfo PEM bytes to detect key substitution attacks.

---

## HTML document access

**Open HTML** asks for a single document. For **Auto**, choose only the folder containing that page and its related files. Android grants access to the selected folder and its subfolders. VeilFrame lists the required directories and opens referenced files by name. A page can name files you did not intend to share. If the folder contains private data, choose files manually or skip them. The importer does not persist the folder grant.

The viewer disables direct file and content URL access inside WebView. It serves imported content from a temporary origin. Network access starts off for each new document. When a page needs both files and internet, VeilFrame finishes local selection before asking about HTTPS. The same file decision applies to preview and PDF export.

An embedded PNG download requires a confirmation and a user-selected destination. Avoid opening unexpected content from untrusted senders. If a document requires external scripts, consider whether the source and the requested hosts are trustworthy before enabling Internet.

## Reporting a Vulnerability

If you discover a security vulnerability, cryptographic flaw, or potential metadata leak in VeilFrame:

1. **Do not open a public GitHub issue.**
2. Please send a detailed report to the maintainers via GitHub Private Security Advisory or email.
3. Include:
   - Description of the vulnerability or leakage vector.
   - Steps to reproduce with sample media (please ensure no personal or sensitive data is included in reproduction files).
   - Expected vs. actual behavior.
   - Potential impact on user privacy or audit integrity.

We appreciate responsible disclosure and will respond within 48 hours to validate and address reported issues.
