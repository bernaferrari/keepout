/*
 * Copyright 2026 RethinkDNS and its authors
 */
package com.bernaferrari.bravedns.database

internal suspend fun lookupAsnsInBatches(ipInfoDao: IpInfoDAO, ips: List<String>): Map<String, IpInfo> =
    ips.chunked(SQLITE_BIND_LIMIT).flatMap { ipInfoDao.getByIps(it) }.associateBy { it.ip }
