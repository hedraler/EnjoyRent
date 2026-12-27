"""Repeat real failure and restart tests after a Sentinel transition. Retain prior evidence."""
import checkpoint
import runner
import secrets
from verify_coupons import gate_tests
from verify_issuer import verify


def main():
    runner.check()
    folder = checkpoint.EVIDENCE.parent / '06' / ('coupon-fence-' + secrets.token_hex(6))
    folder.mkdir(parents=True,exist_ok=False)
    gate_tests('test',folder)
    verify('test',folder)
    print('PASS', folder.name)


if __name__ == '__main__':
    main()
