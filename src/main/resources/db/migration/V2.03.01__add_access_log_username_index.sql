-- The login throttle looks up an account's past IPs on each refused attempt, which are most
-- frequent while the server is under attack.
create index access_log_username_ip on access_log (username, ip);
