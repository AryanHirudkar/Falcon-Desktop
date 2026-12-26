package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Share;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseAuthService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Isolated unit and integration test suite for Falcon's Cross-Device Folder Sharing Model.
 * Verifies manifest generation, path security, local SQLite persistence, cloud record parsing,
 * virtual root containment across operating systems, expiry, and revocation without requiring remote mutations.
 */
public class TestCrossDeviceFolderSharingModel {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + label);
        } else {
            failed++;
            System.err.println("  [FAIL] " + label);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== Falcon: Cross-Device Folder Sharing Model Verification ===");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            ShareService shareService = new ShareService();

            // 1. Path Safety & Traversal Detection Tests
            System.out.println("\n--- Section 1: Relative Path Validation & Traversal Rejection ---");
            check("Reject parent directory traversal '../secret.txt'",
                ShareService.containsTraversalSegment("../secret.txt"));
            check("Reject nested traversal 'docs/../../etc/passwd'",
                ShareService.containsTraversalSegment("docs/../../etc/passwd"));
            check("Reject Windows backslash traversal 'docs\\..\\secret.txt'",
                ShareService.containsTraversalSegment("docs\\..\\secret.txt"));
            check("Accept legitimate subfolder path 'docs/specs/arch.png'",
                !ShareService.containsTraversalSegment("docs/specs/arch.png"));
            check("Accept leaf filename 'report.txt'",
                !ShareService.containsTraversalSegment("report.txt"));

            // 2. Child Manifest Serialization & Parsing
            System.out.println("\n--- Section 2: Manifest Serialization & Leaf Filename Consistency ---");
            List<ShareService.FolderShareItem> items = new ArrayList<>();
            items.add(new ShareService.FolderShareItem(
                101, "notes.txt", "notes.txt", "", 1, "2026-10-19 12:00:00", "users/1/backups/notes_v1.bak", "C:/Repo/notes.txt"
            ));
            items.add(new ShareService.FolderShareItem(
                102, "arch.png", "specs/arch.png", "specs", 2, "2026-10-19 12:05:00", "users/1/backups/arch_v2.bak", "C:/Repo/specs/arch.png"
            ));

            String manifestJson = shareService.serializeFolderManifest(items);
            check("Manifest JSON serialized as array", manifestJson != null && manifestJson.startsWith("[") && manifestJson.endsWith("]"));
            check("Manifest JSON contains relative paths", manifestJson.contains("\"relative_path\":\"notes.txt\"") && manifestJson.contains("\"relative_path\":\"specs/arch.png\""));
            check("Manifest JSON contains remote paths", manifestJson.contains("\"remote_path\":\"users/1/backups/notes_v1.bak\""));

            // 3. Local SQLite Persistence of Cross-Device Folder Share
            System.out.println("\n--- Section 3: SQLite Persistence of Cross-Device Folder Share ---");
            String ownerUuid = "11111111-1111-1111-1111-111111111111";
            String recipientUuid = "22222222-2222-2222-2222-222222222222";
            int cloudShareId = 9901;
            String token = UUID.randomUUID().toString();
            String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

            String insertSql = """
                INSERT INTO shares (
                    user_id, backup_id, visibility, recipient_id, permissions,
                    share_token, created_at, status, cloud_share_id,
                    owner_supabase_id, recipient_supabase_id, backup_remote_path, share_type,
                    file_name, version, owner_username, recipient_username,
                    target_type, folder_id, shared_folder_path, folder_manifest_json
                ) VALUES (
                    -1, 0, 'PRIVATE', 2, 'READ,DOWNLOAD',
                    ?, ?, 'ACTIVE', ?,
                    ?, ?, ?, 'CROSS_DEVICE',
                    'Projects/Alpha', 2, 'AliceCloud', 'BobLocal',
                    'FOLDER', 0, 'Projects/Alpha', ?
                )
                """;

            int localShareId = -1;
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement pstmt = conn.prepareStatement(insertSql, PreparedStatement.RETURN_GENERATED_KEYS)) {
                pstmt.setString(1, token);
                pstmt.setString(2, now);
                pstmt.setInt(3, cloudShareId);
                pstmt.setString(4, ownerUuid);
                pstmt.setString(5, recipientUuid);
                pstmt.setString(6, "folder://" + ownerUuid + "/alpha");
                pstmt.setString(7, manifestJson);
                pstmt.executeUpdate();
                try (ResultSet rs = pstmt.getGeneratedKeys()) {
                    if (rs.next()) localShareId = rs.getInt(1);
                }
            }
            check("Local SQLite row inserted for incoming cross-device folder share", localShareId > 0);

            // 4. Query & Model Validation
            System.out.println("\n--- Section 4: Share Model & Folder Type Verification ---");
            Share retrievedShare = shareService.getShareById(localShareId);
            check("Retrieved share is non-null", retrievedShare != null);
            check("Share recognizes isFolderShare()", retrievedShare != null && retrievedShare.isFolderShare());
            check("Target type is 'FOLDER'", retrievedShare != null && "FOLDER".equalsIgnoreCase(retrievedShare.getTargetType()));
            check("Share type is 'CROSS_DEVICE'", retrievedShare != null && "CROSS_DEVICE".equalsIgnoreCase(retrievedShare.getShareType()));
            check("Cloud share ID matches remote ID", retrievedShare != null && retrievedShare.getCloudShareId() != null && retrievedShare.getCloudShareId() == cloudShareId);

            // 5. Cross-Device Manifest Deserialization & Boundary Containment
            System.out.println("\n--- Section 5: Cross-Device Manifest Deserialization & Virtual Root Containment ---");
            List<ShareService.FolderShareItem> resolvedItems = shareService.resolveActiveFolderShareItems(retrievedShare);
            check("Resolved exactly 2 items from cross-device manifest", resolvedItems.size() == 2);
            check("First item relative path is 'notes.txt'", resolvedItems.size() > 0 && "notes.txt".equals(resolvedItems.get(0).getRelativePath()));
            check("Second item relative path is 'specs/arch.png'", resolvedItems.size() > 1 && "specs/arch.png".equals(resolvedItems.get(1).getRelativePath()));

            // 6. Path Traversal & Tampering Rejection in Manifest
            System.out.println("\n--- Section 6: Tampered Manifest Ingestion Protection ---");
            String tamperedJson = """
                [
                    {"file_name":"legit.txt","relative_path":"legit.txt","version":1,"backup_remote_path":"users/1/backups/legit.bak"},
                    {"file_name":"passwd","relative_path":"../../../../etc/passwd","version":1,"backup_remote_path":"users/1/backups/pw.bak"},
                    {"file_name":"win.ini","relative_path":"C:\\win.ini","version":1,"backup_remote_path":"users/1/backups/win.bak"},
                    {"file_name":"stream","relative_path":"data:stream","version":1,"backup_remote_path":"users/1/backups/stream.bak"}
                ]
                """;
            retrievedShare.setFolderManifestJson(tamperedJson);
            List<ShareService.FolderShareItem> safeList = shareService.resolveActiveFolderShareItems(retrievedShare);
            check("All 3 traversal/illegal items were rejected; only 1 legit item resolved", safeList.size() == 1);
            check("Remaining item is 'legit.txt'", safeList.size() == 1 && "legit.txt".equals(safeList.get(0).getRelativePath()));

            // 7. Revocation & Expiry Enforcement
            System.out.println("\n--- Section 7: Immediate Expiry & Revocation Propagation ---");
            retrievedShare.setFolderManifestJson(manifestJson); // restore valid manifest
            retrievedShare.setStatus("REVOKED");
            check("REVOKED folder share returns 0 active items",
                shareService.resolveActiveFolderShareItems(retrievedShare).isEmpty());

            retrievedShare.setStatus("ACTIVE");
            retrievedShare.setExpiresAt(LocalDateTime.now().minusHours(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            check("Share expired in SQLite status check", retrievedShare.isExpired());

            // 8. Parse Share Records Format Compatibility
            System.out.println("\n--- Section 8: Cloud Share Record Parsing Compatibility ---");
            String simulatedCloudJson = """
                [
                    {
                        "id": 9902,
                        "owner_supabase_id": "11111111-1111-1111-1111-111111111111",
                        "recipient_supabase_id": "22222222-2222-2222-2222-222222222222",
                        "backup_remote_path": "folder://11111111-1111-1111-1111-111111111111/docs",
                        "file_name": "Documentation",
                        "version": 3,
                        "visibility": "PRIVATE",
                        "status": "ACTIVE",
                        "created_at": "2026-10-19 14:00:00",
                        "target_type": "FOLDER",
                        "shared_folder_path": "Docs/API"
                    }
                ]
                """;
            // Reflectively or directly invoke parseShareRecords
            java.lang.reflect.Method parseMethod = ShareService.class.getDeclaredMethod("parseShareRecords", String.class);
            parseMethod.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<ShareService.ShareRecord> parsed = (List<ShareService.ShareRecord>) parseMethod.invoke(shareService, simulatedCloudJson);

            check("Parsed 1 cloud share record", parsed.size() == 1);
            if (parsed.size() == 1) {
                ShareService.ShareRecord r = parsed.get(0);
                check("Extracted targetType == 'FOLDER'", "FOLDER".equals(r.targetType));
                check("Extracted sharedFolderPath == 'Docs/API'", "Docs/API".equals(r.sharedFolderPath));
                check("Extracted remote descriptor path", r.backupRemotePath.startsWith("folder://"));
            }

            // Summary
            System.out.println("\n=======================================================");
            System.out.println("Cross-Device Folder Sharing Model Tests: " + passed + " Passed, " + failed + " Failed.");
            System.out.println("=======================================================");

            if (failed > 0) {
                System.exit(1);
            }
        }
    }
}
