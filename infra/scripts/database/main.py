"""Entry point shared by the PowerShell commands. Keep sensitive error details out of logs."""
import argparse
import sys

from common import DatabaseError, config, connect
from schema import initialize
from verification import check_schema, verify_data


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("operation", choices=["init", "check", "backup", "restore", "seed", "identity-key"])
    parser.add_argument("--test", action="store_true")
    parser.add_argument("--no-demo", action="store_true")
    parser.add_argument("--base-url")
    parser.add_argument("--backup")
    args = parser.parse_args()
    cfg = config()
    name = cfg["MYSQL_TEST_DATABASE" if args.test else "MYSQL_DATABASE"]
    if args.operation == "init":
        initialize(cfg, args.test, not args.no_demo)
    elif args.operation == "identity-key":
        from identity_key import ensure
        ensure(cfg, args.test)
    elif args.operation == "check":
        check_schema(name)
        with connect(cfg, args.test) as db:
            verify_data(db)
    elif args.operation == "seed":
        from demo import seed
        seed(cfg, args.test, args.base_url)
    elif args.operation == "backup":
        from backup import backup
        backup(cfg, args.test)
    elif args.operation == "restore":
        from backup import restore
        restore(cfg, args.backup)


if __name__ == "__main__":
    try:
        main()
    except DatabaseError as error:
        sys.exit(str(error))
    except Exception as error:
        # MySQL, HTTP and crypto exceptions may include SQL row text or credential values.
        code = error.args[0] if error.args and isinstance(error.args[0], int) else "n/a"
        sys.exit(f"Local database operation failed ({type(error).__name__}, code {code}). "
                 "Check the local service, Python dependencies and .env.")
