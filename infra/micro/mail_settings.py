"""The isolated inbox is always the default. Only an explicit dev launch may use SMTP."""
from __future__ import annotations

import re
import sys
from pathlib import Path

import lab
from dotenv import dotenv_values

FIELDS = ('SMTP_HOST', 'SMTP_PORT', 'SMTP_USERNAME', 'SMTP_PASSWORD',
          'SMTP_FROM', 'SMTP_TLS_MODE', 'REGISTRATION_CODE_KEY')


class InvalidMailSettings(ValueError):
    """Only parameter names may be disclosed to the command-line client."""


def validate(values):
    keys = {name: values.get(name) or '' for name in FIELDS}
    missing = [key for key, value in keys.items() if not value.strip()]
    if missing:
        raise InvalidMailSettings('Missing settings in enjoy-rent/.env: ' + ', '.join(missing))
    for key, value in keys.items():
        if any(ord(c)<32 or ord(c)==127 for c in value):
            raise InvalidMailSettings('Control character in ' + key)
    if not re.fullmatch(r'(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?'
                        r'(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*', keys['SMTP_HOST']):
        raise InvalidMailSettings('Invalid SMTP_HOST')
    if not re.fullmatch('[0-9]{1,5}',keys['SMTP_PORT']) or not 1 <= int(keys['SMTP_PORT']) <= 65535:
        raise InvalidMailSettings('Invalid SMTP_PORT')
    keys['SMTP_TLS_MODE'] = keys['SMTP_TLS_MODE'].upper()
    if keys['SMTP_TLS_MODE'] not in ('STARTTLS', 'SSL'):
        raise InvalidMailSettings('SMTP_TLS_MODE must be STARTTLS or SSL')
    if not re.fullmatch(r"[\w.+%'-]{1,64}@[A-Za-z0-9.-]{1,253}",keys['SMTP_FROM']):
        raise InvalidMailSettings('SMTP_FROM must be a single mailbox')
    if len(keys['REGISTRATION_CODE_KEY'].strip().encode('utf8')) < 32:
        raise InvalidMailSettings('REGISTRATION_CODE_KEY must contain at least 32 UTF-8 bytes')
    return keys


def external(path: Path = lab.ROOT / '.env'):
    if not path.is_file():
        raise InvalidMailSettings('Missing enjoy-rent/.env')
    return validate(dotenv_values(path, encoding='utf-8-sig', interpolate=False))


def for_user(env, folder, port, mode):
    if mode == 'smtp':
        if env != 'dev':
            raise InvalidMailSettings('SMTP is restricted to an explicit dev launch')
        return external()
    if mode != 'local':
        raise InvalidMailSettings('Mail mode must be local or smtp')
    return dict(SMTP_HOST='127.0.0.1', SMTP_PORT=str(port), SMTP_TLS_MODE='LOCAL',
                SMTP_FROM='enjoyrent@example.invalid',
                REGISTRATION_CODE_KEY=(folder/'keys/verification.key').read_text('ascii'))


if __name__ == '__main__':
    try:
        external()
    except InvalidMailSettings as error:
        sys.exit(str(error))
    print('SMTP settings passed local validation. No connection was made.')
