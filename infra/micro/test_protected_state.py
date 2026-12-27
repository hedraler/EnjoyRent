"""Deliberately corrupted private inventories and simulated volume reports. No Docker or live database writes."""
from copy import deepcopy
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import deploy
import protected_state as guard


class StateTest(unittest.TestCase):
    def setUp(self):
        self.pin={
            'project':'fixture', 'volumes':{'fixture_db':'first'},'common':{'lab.json':'expected'},
            'keys':{env:{'key':env} for env in ('test','dev')},
            'sqlite':{env:{'assistant':9,'projection':6} for env in ('test','dev')},
        }
        self.actual=deepcopy(self.pin)

    def reject(self):
        with self.assertRaises(RuntimeError):guard.compare(self.pin,self.actual)

    def test_unchanged_and_schema_growth(self):
        guard.compare(self.pin,self.actual)
        self.actual['sqlite']['dev']['assistant'] += 1
        guard.compare(self.pin,self.actual)

    def test_missing_volume(self):
        self.actual['volumes'].clear()
        self.reject()

    def test_recreated_same_name(self):
        self.actual['volumes']['fixture_db']='later'
        self.reject()

    def test_other_project(self):
        self.actual['project']='other'
        self.reject()

    def test_unknown_common_config(self):
        self.actual['common']['lab.json']='changed'
        self.reject()

    def test_swapped_key(self):
        self.actual['keys']['dev']=self.actual['keys']['test']
        self.reject()

    def test_sqlite_schema_rollback_is_rejected_independently(self):
        for env in ('dev','test'):
            for name in ('assistant','projection'):
                with self.subTest(env=env, name=name):
                    self.actual=deepcopy(self.pin)
                    self.actual['sqlite'][env][name] -= 1
                    self.reject()

    def test_projection_replaced(self):
        self.actual['sqlite']['test']['projection']=0
        self.reject()

    def test_no_bootstrap_without_seal(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(guard,'SEAL',Path(folder)/'missing.json'), \
                patch.object(guard.runner,'check'), patch.object(guard.lab,'compose') as compose:
            with self.assertRaises(RuntimeError):deploy.infra('test')
            compose.assert_not_called()
            self.assertEqual([],list(Path(folder).iterdir()))

    def test_missing_sqlite_is_not_created(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(guard.lab,'LOCAL',Path(folder)), \
                patch.object(guard.runner,'check'):
            with self.assertRaises(RuntimeError):guard.local_storage('dev')
            self.assertEqual([],list(Path(folder).iterdir()))

    def test_foreign_volume_label(self):
        volumes=' '.join(guard.VOLUMES)
        with patch.object(guard.runner,'check'), patch.object(guard.lab,'compose',return_value=volumes), \
                patch.object(guard.lab,'docker',return_value='fixture_db|now|db|foreign|local'):
            with self.assertRaises(RuntimeError):guard.volume_ids()


if __name__=='__main__':
    unittest.main()
