/* Declares the SQLite3MC and statically linked sqlite-vec symbols Kira's code may reference; SQLiter binds the rest of the SQLite API. */
const char *sqlite3mc_version(void);
int kira_register_sqlite_vec(void);
