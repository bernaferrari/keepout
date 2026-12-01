/*
 * Copyright 2026 RethinkDNS and its authors
 */
package com.bernaferrari.bravedns.database

import androidx.paging.PagingSource
import androidx.room3.Dao
import androidx.room3.Query
import com.bernaferrari.bravedns.data.AppConnection
import kotlinx.coroutines.flow.Flow

@Dao
interface AppStatsDao {

    @Query(
        """
               SELECT uid as uid,
                   '' as ipAddress,
                   0 as port,
                   COUNT(*) as count,
                   0 as blocked,
                   '' as flag,
                   appName as appOrDnsName,
                   0 as downloadBytes,
                   0 as uploadBytes,
                   0 as totalBytes
               FROM ConnectionTracker
               WHERE downloadBytes = 0
                   AND uploadBytes = 0
                   AND isBlocked = 0
                   AND duration = 0
                   AND synack = 0
                    AND message = ''
                    AND timeStamp > :to
                GROUP BY uid
                ORDER BY count DESC
                LIMIT 7
                """
    )
    fun getTopActiveConns(to: Long): Flow<List<AppConnection>>

    @Query(
        """
            SELECT uid as uid,
                '' as ipAddress,
                0 as port,
                COUNT(*) as count,
                0 as blocked,
                '' as flag,
                appName as appOrDnsName,
                0 as downloadBytes,
                0 as uploadBytes,
                0 as totalBytes
            FROM ConnectionTracker
            WHERE downloadBytes = 0
                AND uploadBytes = 0
                AND isBlocked = 0
                AND duration = 0
                AND synack = 0
                AND message = ''
                AND timeStamp >= :to
            GROUP BY uid
            ORDER BY count DESC
            """
    )
    fun getAllActiveConns(to: Long): PagingSource<Int, AppConnection>

    @Query(ALLOWED_APPS + " LIMIT 7")
    fun getMostAllowedApps(to: Long): Flow<List<AppConnection>>

    @Query(ALLOWED_APPS)
    fun getAllAllowedApps(to: Long): PagingSource<Int, AppConnection>

    @Query(BLOCKED_APPS + " LIMIT 7")
    fun getMostBlockedApps(to: Long): Flow<List<AppConnection>>

    @Query(BLOCKED_APPS)
    fun getAllBlockedApps(to: Long): PagingSource<Int, AppConnection>
}

private const val ALLOWED_APPS = """
    SELECT uid, '' AS ipAddress, 0 AS port, COUNT(*) AS count, '' AS flag, 0 AS blocked,
           MIN(appName) AS appOrDnsName, SUM(downloadBytes) AS downloadBytes,
           SUM(uploadBytes) AS uploadBytes, SUM(downloadBytes + uploadBytes) AS totalBytes
    FROM ConnectionTracker
    WHERE isBlocked = 0 AND timeStamp > :to
    GROUP BY uid ORDER BY count DESC, totalBytes DESC, uid
"""

private const val BLOCKED_APPS = """
    SELECT uid, '' AS ipAddress, 0 AS port, COUNT(*) AS count, '' AS flag, 1 AS blocked,
           MIN(appName) AS appOrDnsName, 0 AS downloadBytes, 0 AS uploadBytes, 0 AS totalBytes
    FROM ConnectionTracker
    WHERE isBlocked = 1 AND timeStamp > :to
    GROUP BY uid ORDER BY count DESC, uid
"""
