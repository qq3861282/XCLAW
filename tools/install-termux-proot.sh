set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y proot
if ! command -v python3 >/dev/null 2>&1; then
  apt-get install -y python
fi
python3 -c 'import sys; assert sys.version_info >= (3, 9), "Python 3.9+ is required"'
python3 -m pip --version
# Official PyPI installation keeps the launcher compatible with the existing
# Python version. Some Termux repository builds hardcode a newer interpreter.
python3 -m pip install --no-deps proot-distro==5.10.3
python3 -c 'from importlib.metadata import version; value = version("proot-distro"); assert value == "5.10.3"; print("proot-distro " + value)'
echo 'stage=installed'
