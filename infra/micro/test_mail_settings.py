"""Offline registration mail configuration checks. No SMTP sockets."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import mail_settings as mail


class MailSettingsTest(unittest.TestCase):
    good = dict(SMTP_HOST='test.example.invalid', SMTP_PORT='587', SMTP_USERNAME='sender',
                SMTP_PASSWORD='placeholder-only', SMTP_FROM='test@example.invalid',
                SMTP_TLS_MODE='starttls', REGISTRATION_CODE_KEY='01234567' * 4)

    def test_rejects_each_missing_field(self):
        for key in self.good:
            with self.subTest(key=key), self.assertRaises(mail.InvalidMailSettings) as exc:
                mail.validate(dict(self.good, **{key: ''}))
            self.assertIn(key, str(exc.exception))
            self.assertNotIn(self.good['SMTP_PASSWORD'], str(exc.exception))

    def test_tls_and_port(self):
        for kind in ('STARTTLS','SSL'):
            self.assertEqual(kind,mail.validate(dict(self.good,SMTP_TLS_MODE=kind.lower()))['SMTP_TLS_MODE'])
        for patching in (dict(SMTP_TLS_MODE='LOCAL'),dict(SMTP_TLS_MODE='none'),dict(SMTP_PORT='0'),
                         dict(SMTP_PORT='65536'),dict(REGISTRATION_CODE_KEY='short'),dict(SMTP_HOST='host\nport'),
                         dict(SMTP_FROM='sender@example.invalid,b@example.invalid')):
            with self.assertRaises(mail.InvalidMailSettings):
                mail.validate(dict(self.good,**patching))

    def test_read_only_allowlist_and_no_expansion(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/'.env'
            payload=dict(self.good,SMTP_PASSWORD='${NO_SUCH_KEY}',EXTRA_UNRELATED='1')
            p.write_text('\n'.join(k+'='+v for k,v in payload.items()), encoding='utf-8-sig')
            data=mail.external(p)
            self.assertEqual(set(mail.FIELDS),set(data))
            self.assertEqual(payload['SMTP_PASSWORD'],data['SMTP_PASSWORD'])

    def test_test_cannot_use_external_transport(self):
        with patch.object(mail,'external') as external:
            for env in ('test','exercise','bench'):
                with self.assertRaises(mail.InvalidMailSettings):
                    mail.for_user(env, None, 0, 'smtp')
            external.assert_not_called()
            with tempfile.TemporaryDirectory() as tmp:
                p=Path(tmp)
                (p/'keys').mkdir()
                (p/'keys/verification.key').write_text('local' * 10)
                conf=mail.for_user('dev',p,24120,'local')
                self.assertEqual(('127.0.0.1','LOCAL','24120'),
                                 (conf['SMTP_HOST'],conf['SMTP_TLS_MODE'],conf['SMTP_PORT']))
                self.assertNotIn('SMTP_PASSWORD',conf)
                external.assert_not_called()


if __name__=='__main__':
    unittest.main()
