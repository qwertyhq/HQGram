# Archive search test

This standalone test links Qt Core and the bundled SQLite. It does not build or
launch Telegram and never reads an account directory.

From the repository root, configure the test with the installed Qt prefix and
build its small executable in a temporary directory.

```sh
cmake -S Telegram/SourceFiles/test/hq_archive_search -B /tmp/hq-archive-search-test \
    -DCMAKE_PREFIX_PATH="$PWD/../Libraries/local/Qt-$QT" -DCMAKE_BUILD_TYPE=Debug
cmake --build /tmp/hq-archive-search-test --parallel 2
/tmp/hq-archive-search-test/hq_archive_search_test
```

The fixture copies a synthetic version 1 database and checks account isolation,
Unicode text matching, literal wildcard characters, sender and date filters,
revision inclusion, pagination and missing-file errors. Both files keep the same
SHA-256 after queries, including the original BLOB values and schema version.
The search uses a read-only connection and needs no schema migration.

The same build also provides `hq_archive_files_test` for stable media filenames,
reusing a stored attachment, failed copies and removing unreferenced files.

The database deletion test compiles the actual AyuDatabase implementation with
the configured Ninja tree and runs it against a temporary database. It checks
shared references across deleted messages and revisions, the last-reference
removal, clearing a chat and clearing an account while preserving another.

```sh
python3 Telegram/SourceFiles/test/run_hq_archive_database.py --build-dir out
```

This test uses explicit checks even when the configured tree is a Release build.
