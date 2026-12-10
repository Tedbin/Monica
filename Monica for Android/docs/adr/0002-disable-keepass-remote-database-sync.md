# Disable KeePass Remote Database Synchronization

This branch does not support opening or synchronizing KeePass databases through WebDAV, OneDrive, or Google Drive. Keep the upstream provider models, Room schema, migrations, and implementation contracts soft-isolated behind disabled reads and no-op guards to reduce conflicts when merging `origin/main`; this does not disable separate application-level cloud backup and restore flows.
