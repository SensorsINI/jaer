"""PackageKit selection and consent boundaries, without a live daemon."""
import runpy
import unittest
from pathlib import Path
from unittest.mock import Mock

helper = runpy.run_path(str(Path(__file__).with_name("jaer-update.py")))
Pk = helper["Pk"]


def package(name="jaer", arch="amd64", info=Pk.InfoEnum.NORMAL):
    candidate = Pk.Package.new()
    candidate.set_id(f"{name};3.10.1;{arch};stable")
    candidate.set_info(info)
    return candidate


def result(*items):
    response = Mock()
    response.get_error_code.return_value = None
    response.get_exit_code.return_value = Pk.ExitEnum.SUCCESS
    response.get_package_array.return_value = list(items)
    return response


class UpdateTests(unittest.TestCase):
    def setUp(self):
        self.client = Mock()
        self.client.refresh_cache.return_value = result()

    def test_only_trusted_jaer(self):
        candidate = package()
        self.client.get_updates.return_value = result(package("other"), candidate)
        self.client.update_packages.return_value = result()
        selected = helper["find_update"](self.client)
        self.client.update_packages.assert_not_called()
        helper["install"](self.client, selected)
        self.client.update_packages.assert_called_once_with(
            1 << int(Pk.TransactionFlagEnum.ONLY_TRUSTED), [candidate.get_id()], None, helper["ignore_progress"], None)

    def test_unavailable(self):
        self.client.get_updates.return_value = result(
            package(arch="arm64"), package(info=Pk.InfoEnum.BLOCKED), package("other"))
        with self.assertRaisesRegex(RuntimeError, "no available"):
            helper["find_update"](self.client)
        self.client.update_packages.assert_not_called()

    def test_refresh_failure(self):
        error = Mock()
        error.get_details.return_value = "offline"
        self.client.refresh_cache.return_value.get_error_code.return_value = error
        with self.assertRaisesRegex(RuntimeError, "offline"):
            helper["find_update"](self.client)
        self.client.get_updates.assert_not_called()

    def test_cancelled_install(self):
        self.client.update_packages.return_value = result()
        self.client.update_packages.return_value.get_exit_code.return_value = Pk.ExitEnum.CANCELLED
        with self.assertRaises(RuntimeError):
            helper["install"](self.client, package())


if __name__ == "__main__":
    unittest.main()
