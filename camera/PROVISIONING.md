# Provisioning one camera

The systemd unit reads `/etc/golfcam/provision.env`. On a new Pi, install a root-owned copy of the example with mode 0600. Generate a different random printable ASCII passphrase for each camera (8–63 characters) using a password manager. Set `GOLFCAM_SETUP_PASSWORD` with a private editor and store the matching value with that camera's inventory entry. The template ships empty. A missing value produces a configuration error. Keep the configured file off Git.

The app requests that camera’s setup passphrase when joining its temporary setup network. The home-network password is entered separately. The API uses HTTP within the setup network. Use trusted local networks for the capture API. [Example environment](config/provision.env.example) · [Service unit](systemd/golfcam-provision.service) · [Provisioner](src/provision.py)
