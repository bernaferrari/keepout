import importlib.util
import io
from pathlib import Path
import unittest
import zipfile

path = Path(__file__).resolve().parents[1] / 'verify-release-apks.py'
spec = importlib.util.spec_from_file_location('release_apks', path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class ReleaseManifestTest(unittest.TestCase):
    badging = "package: name='com.bernaferrari.keepout' versionCode='1' versionName='1'"
    tree = '''E: manifest
  E: application
    E: activity-alias
      A: android:name="LauncherAliasAppLock"
    E: service
      A: android:name="com.bernaferrari.bravedns.service.BraveVPNService"
      A: android:permission="android.permission.BIND_VPN_SERVICE"
'''


    @staticmethod
    def archive_with(entries):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, 'w') as archive:
            for name, data in entries.items():
                archive.writestr(name, data)
        buffer.seek(0)
        return zipfile.ZipFile(buffer)

    def test_play_billing_check_passes_clean_dex_entries(self):
        with self.archive_with({'classes.dex': b'clean-dex', 'classes2.dex': b'other-clean-dex'}) as archive:
            module.check_no_play_billing(archive)

    def test_play_billing_check_rejects_billing_reference_in_any_dex(self):
        for name in ('classes.dex', 'classes2.dex'):
            with self.subTest(name=name), self.archive_with({name: b'xxLcom/android/billingclient/xx'}) as archive:
                with self.assertRaisesRegex(ValueError, 'must not contain Play Billing classes'):
                    module.check_no_play_billing(archive)

    def test_play_billing_check_ignores_non_dex_entries(self):
        with self.archive_with({'resources.arsc': b'Lcom/android/billingclient/'}) as archive:
            module.check_no_play_billing(archive)

    def test_correct_release_identity_and_protected_vpn_pass(self):
        module.check_manifest(self.badging, self.tree, 1)

    def test_debuggable_and_test_only_releases_are_rejected(self):
        with self.assertRaises(ValueError):
            module.check_manifest(self.badging + '\napplication-debuggable', self.tree, 1)
        with self.assertRaises(ValueError):
            module.check_manifest(self.badging, self.tree + '\n A: android:testOnly(0x123)=(type 0x12)0xffffffff', 1)


    def test_matching_version_name_passes_when_expected(self):
        module.check_manifest(self.badging, self.tree, 1, expected_version_name='1')

    def test_wrong_or_missing_version_name_is_rejected_when_expected(self):
        with self.assertRaisesRegex(ValueError, 'version name'):
            module.check_manifest(self.badging.replace("versionName='1'", "versionName='2'"), self.tree, 1, expected_version_name='1')
        with self.assertRaisesRegex(ValueError, 'version name'):
            module.check_manifest(self.badging.replace(" versionName='1'", ''), self.tree, 1, expected_version_name='1')

    def test_wrong_identity_version_or_unprotected_vpn_are_rejected(self):
        with self.assertRaises(ValueError):
            module.check_manifest(self.badging.replace("versionCode='1'", "versionCode='30000001'"), self.tree, 1)
        with self.assertRaises(ValueError):
            module.check_manifest(self.badging.replace('com.bernaferrari.keepout', 'com.other.app'), self.tree, 1)
        with self.assertRaises(ValueError):
            module.check_manifest(self.badging, self.tree.replace('android.permission.BIND_VPN_SERVICE', 'other.permission'), 1)


if __name__ == '__main__':
    unittest.main()
