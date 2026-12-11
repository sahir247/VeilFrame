package com.veilframe.app.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiBundleSecretMaskingTest {
    @Test
    fun yamlBlockScalarsAreMaskedBeforeSingleLineAssignments() {
        val cases = listOf(
            "AWS_SECRET_ACCESS_KEY: |\n  example-first\n  example-second\n",
            "\"client_secret\": >- # folded\n  example-first\n  example-second\n",
            "password: |2-\n  example-first\n  example-second\n"
        )
        for (input in cases) {
            val masked = AiBundleEngine.maskSecrets(input + "ordinary: public\n")
            assertTrue(masked.contains("[REDACTED_SECRET]"))
            assertFalse(masked.contains("example-first"))
            assertFalse(masked.contains("example-second"))
            assertTrue(masked.contains("ordinary: public"))
        }
    }

    @Test
    fun incompletePrivateKeyAndAdditionalCredentialContainersAreConservative() {
        val input = "-----BEGIN OPENSSH PRIVATE KEY-----\nexample-incomplete-key"
        assertFalse(AiBundleEngine.maskSecrets(input).contains("example-incomplete-key"))
        assertTrue(AiBundleEngine.isSensitiveFileName("production.tfvars"))
        assertTrue(AiBundleEngine.isSensitiveFileName("production.tfvars.json"))
        assertTrue(AiBundleEngine.isSensitiveFileName("service-account-prod.json"))
    }

    @Test
    fun masksRecognizedModernAndStructuredCredentials() {
        val examples = listOf(
            "password = \"short!9\"",
            "github_pat_" + "a".repeat(40),
            "-----BEGIN PRIVATE KEY-----\nexample-fake-private-material\n-----END PRIVATE KEY-----",
            "Bearer fakeBearerToken012345",
            "Authorization: Bearer fakeBearerToken012345",
            "eyJfakeHeader.eyJfakePayload.fakeSignature",
            "postgresql://user:fakePassword@localhost/db",
            "sk-proj-" + "X".repeat(30)
        )
        for (example in examples) {
            val masked = AiBundleEngine.maskSecrets(example)
            assertTrue(masked.contains("[REDACTED_SECRET]"))
            assertFalse(masked.contains(example))
            assertFalse(masked.contains("fakeBearerToken012345"))
        }
    }

    @Test
    fun excludesCredentialContainersWithoutDependingOnTextPatterns() {
        listOf(".env", ".env.production", "ID_ED25519", "release.JKS", "service-account.json",
            "keystore.properties", "private.pem", "client.p12", ".npmrc").forEach {
            assertTrue(it, AiBundleEngine.isSensitiveFileName(it))
        }
        listOf(".env.example", "MainActivity.kt", "package.json", "readme.md").forEach {
            assertFalse(it, AiBundleEngine.isSensitiveFileName(it))
        }
    }

    @Test fun credentialDirectoryIdentityIsCheckedBeforeRootOrAliasAdmission() {
        for(path in listOf(".docker/config.json",".aws/config",".ssh/custom_key",
            ".config/gcloud/access_tokens.db",".config/gh/hosts.yml","nested/.kube/config")) {
            assertTrue(path,AiBundleEngine.isSensitiveContainerPath("project",path))
        }
        assertTrue(AiBundleEngine.isSensitiveContainerPath(".docker","config.json"))
        assertTrue(AiBundleEngine.isSensitiveContainerPath(".AWS","config"))
        assertTrue(AiBundleEngine.isSensitiveContainerPath(null,"credentials.json"))
        assertFalse(AiBundleEngine.isSensitiveContainerPath("project","src/config.json"))
        assertFalse(AiBundleEngine.isSensitiveContainerPath("project",".env.example"))
        assertFalse(AiBundleEngine.isSensitiveContainerPath("docker","config.json"))
    }

    @Test
    fun reviewSnapshotRejectsSameLengthSameTimestampMutation() {
        val root = java.nio.file.Files.createTempDirectory("bundle_mutation").toFile()
        try {
            val source = java.io.File(root, "bundle.txt").apply { writeText("original") }
            val timestamp = source.lastModified()
            val owned = java.io.File(root, "owned")
            val snapshot = java.io.File(owned, source.name)
            var checkpoints = 0
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                BundleReviewReader.freeze(source, snapshot) {
                    // Third checkpoint is after the original copy has closed.
                    if (++checkpoints == 3) {
                        source.writeText("modified")
                        check(source.setLastModified(timestamp))
                        check(source.lastModified() == timestamp)
                    }
                }
            }
            org.junit.Assert.assertEquals("modified", source.readText())
            assertFalse(owned.exists())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun reviewCanReachEveryCharacterWithoutSplittingUnicode() {
        val file = java.io.File.createTempFile("bundle_review", ".txt")
        try {
            val content = "abc😀def ghi café"
            file.writeText(content)
            var offset = 0L
            val restored = StringBuilder()
            do {
                val page = BundleReviewReader.read(file, offset, 4)
                restored.append(page.text)
                val next = page.nextOffset
                if (next == null) break
                offset = next
            } while (true)
            org.junit.Assert.assertEquals(content, restored.toString())
        } finally { file.delete() }
    }

    @Test
    fun reviewUsesByteOffsetsAndRejectsInvalidUtf8() {
        val file = java.io.File.createTempFile("bundle_byte_review", ".txt")
        try {
            file.writeText("ab😀éz")
            val first = BundleReviewReader.read(file, 0, 4)
            org.junit.Assert.assertEquals("ab😀", first.text)
            org.junit.Assert.assertEquals(6L, first.nextOffset)
            val second = BundleReviewReader.read(file, 6, 2)
            org.junit.Assert.assertEquals("é", second.text)
            org.junit.Assert.assertEquals(8L, second.nextOffset)
            org.junit.Assert.assertEquals("z", BundleReviewReader.read(file, 8, 2).text)
            org.junit.Assert.assertThrows(java.nio.charset.CharacterCodingException::class.java) {
                BundleReviewReader.read(file, 3, 2)
            }
            file.writeBytes(byteArrayOf(0xC0.toByte(), 0x80.toByte()))
            org.junit.Assert.assertThrows(java.nio.charset.CharacterCodingException::class.java) {
                BundleReviewReader.read(file, 0, 2)
            }
        } finally { file.delete() }
    }

    @Test
    fun reviewConsentIsRequiredUntilLastPageAndBlockedDuringLoads() {
        val gate = BundleReviewGate()
        assertFalse(gate.canTransfer(true))
        gate.loaded(false)
        assertFalse(gate.canTransfer(false))
        assertTrue(gate.canTransfer(true))
        gate.loading()
        assertFalse(gate.canTransfer(true))
        gate.loaded(true)
        assertTrue(gate.canTransfer(false))
        gate.loading()
        assertFalse(gate.canTransfer(false))
        gate.loaded(false)
        assertTrue(gate.canTransfer(false))
    }

    @Test
    fun additionalCredentialSchemesAreMasked() {
        listOf("Basic dGVzdDp0ZXN0", "glpat-" + "x".repeat(24),
            "client_secret=exampleSecretValue", "hf_" + "a".repeat(32)).forEach {
            assertTrue(AiBundleEngine.maskSecrets(it).contains("[REDACTED_SECRET]"))
        }
    }

    @Test
    fun reviewedSnapshotRejectsSameLengthMutationAtTransfer() {
        val root=java.nio.file.Files.createTempDirectory("review_identity").toFile()
        try {
            val source=java.io.File(root,"bundle.json").apply { writeText("value=A") }
            val snapshotFile=java.io.File(java.io.File(root,"review"),"bundle.json")
            val stamp=BundleReviewReader.freeze(source,snapshotFile)
            BundleReviewReader.verify(snapshotFile,stamp)
            val modified=snapshotFile.lastModified()
            snapshotFile.writeText("value=B")
            snapshotFile.setLastModified(modified)
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                BundleReviewReader.verify(snapshotFile,stamp)
            }
        } finally { root.deleteRecursively() }
    }

    @org.junit.Test fun automaticPathFiltersAreAppliedBeforeAliasAdmission() {
        val engine=AiBundleEngine
        val aliases=AiBundleEngine.ExcludedDocumentIdentities()
        val inputs=listOf("content://test/1" to "source.kt","content://test/1" to "src/test/FooTest.kt",
            "content://test/2" to "data.png","content://test/2" to "data.txt")
        for((uri,path) in inputs) if(engine.automaticFileExclusion(path,10,true)!=null) aliases.exclude(uri)
        org.junit.Assert.assertTrue(inputs.all { aliases.contains(it.first) })
        org.junit.Assert.assertNull(engine.automaticFileExclusion("src/main/Foo.kt",10,true))
        org.junit.Assert.assertEquals("input exceeds 500 KiB",engine.automaticFileExclusion("text.txt",512001,false))
    }

    @org.junit.Test
    fun reviewSnapshotDoesNotFollowSourceReplacement() {
        val root = java.nio.file.Files.createTempDirectory("bundle_snapshot").toFile()
        try {
            val source = java.io.File(root, "bundle.md").apply { writeText("reviewed first") }
            val snapshot = java.io.File(java.io.File(root, "owned"), source.name)
            BundleReviewReader.freeze(source, snapshot)
            source.writeText("different content")
            org.junit.Assert.assertEquals("reviewed first", BundleReviewReader.read(snapshot, 0).text)
        } finally { root.deleteRecursively() }
    }

    @Test
    fun escapedQuotedSecretAndNativeDelimitersFailSafely() {
        val input = """password = "fake\"suffix-secret" """
        assertFalse(AiBundleEngine.maskSecrets(input).contains("suffix-secret"))
        assertFalse(AiBundleEngine.isNativeBundleEntrySafe("file.kt", "before\n  >>>\r\nafter"))
        assertFalse(AiBundleEngine.isNativeBundleEntrySafe("bad\"name.kt", "normal code"))
        assertTrue(AiBundleEngine.isNativeBundleEntrySafe("file.kt", "fun add(a: Int) = a"))
    }

    @Test
    fun masksShortAndEnvironmentNamedCredentials() {
        for ((input, secret) in listOf(
            "password=abc" to "abc",
            "AWS_SESSION_TOKEN=exampleSessionValue" to "exampleSessionValue",
            "DB_PASSWORD=xy" to "xy",
            "OPENAI_API_KEY=exampleProviderValue" to "exampleProviderValue",
            "DATABASE_URL=sqlite:///private-db" to "sqlite:///private-db"
        )) {
            val masked = AiBundleEngine.maskSecrets(input)
            assertTrue(masked.contains("[REDACTED_SECRET]"))
            assertFalse(masked.contains(secret))
        }
        assertTrue(AiBundleEngine.isSensitiveFileName("terraform.tfvars"))
        assertTrue(AiBundleEngine.isSensitiveFileName(".git-credentials"))
    }

    @Test
    fun rejectsUnsafeRelativePaths() {
        for (path in listOf("../secret.txt", "/abs.txt", "src/../secret", "src//file",
            "a\\b", "a\nfile", "src/./file")) {
            assertFalse(path, AiBundleEngine.isSafeBundlePath(path))
            assertFalse(path, AiBundleEngine.isNativeBundleEntrySafe(path, "code"))
        }
        assertTrue(AiBundleEngine.isSafeBundlePath("src/hello world.kt"))
    }

    @Test
    fun explicitExclusionsMatchEveryAliasAndNeverSilentlyIgnoreTypos() {
        val paths = AiBundleEngine.parseExcludedPaths("src/private.kt\nconfig/local.json\n")
        val exclusions = AiBundleEngine.FileExclusions(paths)
        assertFalse(exclusions.excludes("src/Private.kt"))
        assertFalse(exclusions.excludes("other/private.kt"))
        assertTrue(exclusions.excludes("src/private.kt"))
        assertTrue(exclusions.excludes("src/private.kt"))
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { exclusions.requireAllMatched() }
        assertTrue(exclusions.excludes("config/local.json"))
        exclusions.requireAllMatched()
    }

    @Test
    fun explicitExclusionsRejectTraversalAndPreserveFilenameSpaces() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            AiBundleEngine.parseExcludedPaths("../private.kt")
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            AiBundleEngine.FileExclusions(setOf("/private.kt"))
        }
        val paths = AiBundleEngine.parseExcludedPaths("src/a file.kt\n src.kt ")
        assertTrue("src/a file.kt" in paths)
        assertTrue(" src.kt " in paths)
    }

    @Test
    fun documentIdentityExclusionAlsoRejectsEarlierAlias() {
        val excluded = AiBundleEngine.ExcludedDocumentIdentities()
        val inventory = listOf("src/alias.kt" to "provider:42", "private.kt" to "provider:42", "readme.md" to "provider:43")
        val paths = AiBundleEngine.FileExclusions(setOf("private.kt"))
        for ((path, identity) in inventory) if (paths.excludes(path)) excluded.exclude(identity)
        paths.requireAllMatched()
        org.junit.Assert.assertEquals(listOf("readme.md"), inventory.filterNot { excluded.contains(it.second) }.map { it.first })
    }

    @Test
    fun preservesOrdinarySourceText() {
        val source = "fun add(a: Int, b: Int) = a + b"
        assertTrue(AiBundleEngine.maskSecrets(source) == source)
    }

    @Test fun signedUrlsAndOAuthParametersDoNotLeakEncodedSuffixes() {
        val examples = listOf(
            "https://storage.example/test?X-Amz-Signature=synthetic%2Fsecret%3D&public=ok" to "synthetic%2Fsecret%3D",
            "https://storage.example/test?sv=2020&amp;sig=synthetic%2Bsignature&amp;public=ok" to "synthetic%2Bsignature",
            "https://example.invalid/callback?code=synthetic-code&state=public" to "synthetic-code",
            "https://example.invalid/#access_token=example%2Ftoken" to "example%2Ftoken"
        )
        for ((input,secret) in examples) {
            val masked = AiBundleEngine.maskSecrets(input)
            assertFalse(masked.contains(secret))
            assertTrue(masked.contains("[REDACTED_SECRET]"))
        }
    }

    @Test fun pgpArmorAndAdditionalTokenPrefixesAreMasked() {
        val samples = listOf(
            "-----BEGIN PGP PRIVATE KEY BLOCK-----\nsynthetic-private-body\n-----END PGP PRIVATE KEY BLOCK-----",
            "glrt-" + "x".repeat(24), "rk_live_" + "a".repeat(24),
            "whsec_" + "b".repeat(24), "xapp-" + "c".repeat(24)
        )
        for (sample in samples) assertFalse(AiBundleEngine.maskSecrets(sample).contains(sample))
        assertFalse(AiBundleEngine.maskSecrets(samples.first()).contains("synthetic-private-body"))
        assertTrue(AiBundleEngine.isSensitiveFileName("work.ppk"))
    }

    @Test fun namedCredentialsAndAdditionalContainersAreMasked() {
        for((input,value) in listOf(
            "AZURE_STORAGE_CONNECTION_STRING=DefaultEndpointsProtocol=https;AccountKey=syntheticKey;EndpointSuffix=example.invalid" to "syntheticKey",
            "VAULT_TOKEN=shortSynthetic" to "shortSynthetic",
            "NUGET_API_KEY=\"synthetic-value\"" to "synthetic-value",
            "ANTHROPIC_API_KEY=synthetic" to "synthetic")) {
            val masked=AiBundleEngine.maskSecrets(input)
            assertFalse(masked.contains(value))
            assertTrue(masked.contains("[REDACTED_SECRET]"))
        }
        for(name in listOf(".vault-token",".pgpass",".my.cnf",".boto","NuGet.Config"))
            assertTrue(name,AiBundleEngine.isSensitiveFileName(name))
        assertTrue(AiBundleEngine.isSensitiveContainerPath(".terraform.d","credentials.tfrc.json"))
        org.junit.Assert.assertEquals("val endpoint = 123",AiBundleEngine.maskSecrets("val endpoint = 123"))
    }

    @Test fun namedYamlBlockScalarsAreMaskedBeforeScalarAssignment() {
        val names=listOf("VAULT_TOKEN","AZURE_STORAGE_CONNECTION_STRING","NUGET_API_KEY",
            "ANTHROPIC_API_KEY","GITLAB_TOKEN","DOCKER_AUTH_CONFIG","AUTHORIZATION")
        for(name in names) for(indicator in listOf("|",">-","|2+")) {
            val raw="\"$name\": $indicator\n  synthetic-first-line\n  synthetic-second-line\npublic: retained\n"
            val masked=AiBundleEngine.maskSecrets(raw)
            assertFalse(name,masked.contains("synthetic-first-line"))
            assertFalse(name,masked.contains("synthetic-second-line"))
            assertTrue(name,masked.contains("[REDACTED_SECRET]"))
            assertTrue(name,masked.contains("public: retained"))
        }
    }
}
