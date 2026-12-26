package org.triplea.db.dao.user.ban;

import org.jdbi.v3.core.mapper.reflect.ColumnName;

public record RemovedBanRecord(
    @ColumnName("username") String username, @ColumnName("ip") String ip) {}
