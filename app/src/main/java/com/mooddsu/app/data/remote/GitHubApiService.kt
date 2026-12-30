package com.mooddsu.app.data.remote

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

interface GitHubApiService {

    @GET("repos/{owner}/{repo}/releases")
    suspend fun getRepoReleases(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Query("per_page") perPage: Int = 15,
        @Header("If-None-Match") ifNoneMatch: String? = null,
    ): Response<List<GitHubReleaseDto>>

    @GET("orgs/{org}/repos")
    suspend fun getOrgRepos(
        @Path("org") org: String,
        @Query("sort") sort: String = "updated",
        @Query("per_page") perPage: Int = 30,
    ): Response<List<GitHubRepoSummaryDto>>

    @GET("users/{user}/repos")
    suspend fun getUserRepos(
        @Path("user") user: String,
        @Query("sort") sort: String = "updated",
        @Query("per_page") perPage: Int = 30,
    ): Response<List<GitHubRepoSummaryDto>>
}
