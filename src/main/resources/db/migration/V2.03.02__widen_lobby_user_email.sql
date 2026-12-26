-- Same limit as LobbyConstants.EMAIL_MAX_LENGTH.
alter table lobby_user alter column email type varchar(254);
