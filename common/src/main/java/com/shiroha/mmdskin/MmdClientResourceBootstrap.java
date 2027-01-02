package com.shiroha.mmdskin;

import com.shiroha.mmdskin.config.PathConstants;
import org.apache.commons.io.FileUtils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class MmdClientResourceBootstrap {
    private static final int BUFFER = 512;
    private static final long TOO_BIG = 0x6400000;
    private static final int TOO_MANY = 1024;
    private static final long MAX_STOCK_ANIM_BYTES = 256 * 1024;
    private static final Map<String, Set<String>> PREVIOUS_STOCK_ANIMS = Map.of(
            "idle.vmd", Set.of(
                    "37029df72f9b736aef8acbb926b8fc342ab25374d3b439e47a1beb4db5331173",
                    "0acaba9412a4d440c2c2aec7e75830c6e36ab667f4c34dd2cf99b294349fd738",
                    "03c9e1983ac8dafe0ae050a48edc1b518bbc2b3a54be2554b5136347bbb3c07e",
                    "b98bb2c04b0b120c42398d59d59711ae1b4bae5bb9455ae1c6eb79af021f1bf2",
                    "987e0f1d4d362ba293d6d1019e9f97ec2e57a018a04654404ca080546a319483",
                    "9491ba602f81805376f3ce882eb2fe397fc4db33281add59a9b82c2b865e5849"),
            "idle_cute.vmd", Set.of(
                    "4d5c9f9c6ca39ee58e3d8c7b7933acf75487572636472f0fa8989a5d827ed281",
                    "0a2dc352a6a7290a298089719ace8fc21901ca54be5d8a1f94962b28c731c130"),
            "idle_mature.vmd", Set.of(
                    "a1a7a34dbd61c12f847fbc70aa124a27925afef084d1d39a631ea3d03b6c57a7",
                    "7481a78f7b05914dc7de1ab4808bde4eff32ac4c91dc1f540d1d7b5645b3d486",
                    "0f3b2fcfa5697f5e9f9d3ae6e043f2bc6b0bbb1d1ef0795f561586aebd1490b0"),
            "walk.vmd", Set.of(
                    "53040a36c4e183b2a063e05dae72f4a2cfb85599a642678388ffdf2e8d4ead11",
                    "43316e1fa449ff2166fea4e8d6e4823cb4432853c4ded8968cfe1c5aa0eadbaa",
                    "85c2f2dda216609291772b06c2c2949b27306ecc8169dc46e70176c2586e51d1",
                    "36d4ca6307610e9edfff6e49433bced443effad0003bdb7913b8de4e16a9a648",
                    "c27c4f581a873f64171052d2526402585ef313ba272bc4d3745d898f3bcdb2e3",
                    "8a460f0264ca4f933907289f82ea82db99fbe2d8923468a32c314775701501f5",
                    "e3556d6c9d38a553f7b4fb237ff6c431096eca2a854c7fe163d1312e33d91bc3",
                    "6054becfafa955a15b4fe2f81575589ae58046a4fb3a5c80c1c48c4154cddbce",
                    "f2c72a4912dbe56de6829194043a326486b69c9d7551a9738495b35c56e0826c",
                    "c3f5e89baada83795909cba5483104116a02065e4af3b5a2e81ce0593c2af9af"),
            "sprint.vmd", Set.of(
                    "1f18f25f1c47b88225f8616c5e469f33f33156318b85886c197bd2d7ec2a5706",
                    "626f33919cba977069d8e9454e1d0649cd3e1a01c0b100690a28321098a1bf76",
                    "24c5f4bcbfe129f8268b3f4b3580cafcb6ad5ac3a4c63d9c7f7aa9edc7f82a2b",
                    "2d1aa8ae25441a66270f3b59810b7e2dfe82ef4342faaac237a2cfc1118611ca",
                    "78edcb6e6c083103b1676458beb20f5fe92d1a4cd35b865417a55684c7bf8076",
                    "f04a45f86f6e9e413da378827a25eaf6493fd7ce5cd7d4173b23bcc9f36d9e5a",
                    "25b9bb99f7f8ae7b35b398bd7e6d8889121a2bbe6048255de1dc0f466f197386",
                    "c119737ca21f32e483e19dedbaeece9a9e06a7f369f7b92cf2b8ea7c3610a265",
                    "aa058c5f9a6b04267eca25e7431a2f1010c13644f3a8e1fc841b7a3b82850763",
                    "038078a951be0abc8d9e3442efa31930dc02efc7d6f5130777bb99364dc1a3d9",
                    "b61b1516e836925aad8d062ad267d23eba55ac7615c83bcb069f8c989fc0c4b4",
                    "2ab32a8950a07610f830831cb5855364985b971e9a806cbc9c809d54d65a1de2",
                    "fe1cc84479ff55c0af65faccbe81196a71bd22e4782e2705419cb14c08d1c073",
                    "e8ecbdc3da34648b325fad0fe29c1f69c81aa16774c69fe4cac6f868012134d8",
                    "3d685213e3a241fb11b226f46e1e9d10dd7db69212a03c068739893455b8c1be",
                    "e8504c6f4cb43c9c9ef1792c8278a07893f3008b4fa2742afce7a26e4b9c570b",
                    "8bf81bfe1210e2d293cacf8bab1f00115d1a8a79f742057d1f0269783f0053a1",
                    "76caf9f607d4d6156c48832588b5ca242cee56b078a4b9b92c376383e550b03c",
                    "fcd2d7d6f38cb0a027c9de44b94850abe79127cedfde5f98c4cf27b4a9aa7694"),
            "sprintStop.vmd", Set.of(
                    "7cea8c8cd5611524232e8ddb44e633515a96dde77261fd2dee0765033fb547e7",
                    "c93a22e1709f7fbffb84d0a97ae3ec004ed7482e951cf73ca0f0dfe2e2d07fea",
                    "27a59410037078a0429d098a119f12f2a8a7589640a3ee5282da91788e28a629",
                    "d1a8c2c6db1254d6115dca285903df911ec5c9d791353222d479f8960f5cac4f",
                    "ccdcb8802d2d26c0e040a1e47c6e07024a49e3f6b074def4caddd6567af9492b",
                    "4f7a1ce7e446a3a41bba0bdca969142b337e4193c7c2c73ba7114a56dec0be7d",
                    "a0083c38900dc39f1e3a66e9dd2513121036e054713dfddaa91def9833cbf759",
                    "a7e9e804e390b1abb24e7e6f8a29c69ff5dcd7c98847ed401896cd54e0924c36",
                    "f9a264ff0a42d817a2d11ad3ebe513028146f3150694d80417b6e093ad410b32",
                    "6e796a51cae6a786e583c4f4d183e862c54ddfad35b04bc3a6d82c3fbb5df84c"));
    private static final String[] DEFAULT_ANIM_FILES = {
            "Drink.vmd", "crawl.vmd", "die.vmd", "elytraFly.vmd", "idle.vmd", "idle_cute.vmd", "idle_mature.vmd",
            "itemActive_minecraft.bow_Left_using.vmd", "itemActive_minecraft.iron_sword_Right_swinging.vmd",
            "itemActive_minecraft.shield_Left_using.vmd", "itemActive_minecraft.shield_Right_using.vmd",
            "lieDown.vmd", "onClimbable.vmd", "onClimbableDown.vmd", "onClimbableUp.vmd",
            "onHorse.vmd", "ride.vmd", "sleep.vmd", "sneak.vmd",
            "crouch.vmd", "crouch_cute.vmd", "crouch_mature.vmd",
            "crouch_walk.vmd", "crouch_walk_cute.vmd", "crouch_walk_mature.vmd",
            "sprint.vmd", "sprint_cute.vmd", "sprint_mature.vmd",
            "sprintStop.vmd", "sprintStop_cute.vmd", "sprintStop_mature.vmd",
            "swim.vmd", "swingLeft.vmd", "swingRight.vmd",
            "walk.vmd", "walk_cute.vmd", "walk_mature.vmd",
            // v5 使用重新录制的挂点动作，并由运行时兼容不同模型的 Dummy 名称。
            "tacz_hold_rifle_ads_v5.vmd"
    };

    private MmdClientResourceBootstrap() {
    }

    static void initialize() {
        check3DSkinFolder();
        extractDefaultAnimIfNeeded();
        ensureEntityPlayerDirectory();
    }

    private static void ensureEntityPlayerDirectory() {
        PathConstants.ensureDirectoryExists(PathConstants.getEntityPlayerDir());
        PathConstants.ensureDirectoryExists(PathConstants.getCustomAnimDir());
        PathConstants.ensureDirectoryExists(PathConstants.getCustomMorphDir());
        PathConstants.ensureDirectoryExists(PathConstants.getDefaultMorphDir());
        PathConstants.ensureDirectoryExists(PathConstants.getSceneModelDir());
    }

    private static void extractDefaultAnimIfNeeded() {
        File defaultAnimDir = PathConstants.getDefaultAnimDir();
        PathConstants.ensureDirectoryExists(defaultAnimDir);

        for (String fileName : DEFAULT_ANIM_FILES) {
            File targetFile = new File(defaultAnimDir, fileName);
            Path target = targetFile.toPath();
            try {
                boolean exists = targetFile.exists();
                if (exists && !isPreviousStockAnim(fileName, target)) {
                    continue;
                }
                try (InputStream is = MmdSkinClient.class.getResourceAsStream("/assets/mmdskin/default_anim/" + fileName)) {
                    if (is == null) {
                        continue;
                    }
                    if (exists) {
                        if (replaceStockAnim(fileName, is, target)) {
                            MmdSkinClient.logger.info("更新内置默认动画: {}", fileName);
                        }
                    } else {
                        Files.copy(is, target, StandardCopyOption.REPLACE_EXISTING);
                        MmdSkinClient.logger.info("提取默认动画: {}", fileName);
                    }
                }
            } catch (IOException e) {
                MmdSkinClient.logger.warn("提取动画文件失败: " + fileName, e);
            }
        }
    }

    private static boolean isPreviousStockAnim(String fileName, Path target) throws IOException {
        Set<String> hashes = PREVIOUS_STOCK_ANIMS.get(fileName);
        if (hashes == null || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || Files.size(target) > MAX_STOCK_ANIM_BYTES) {
            return false;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(target));
            return hashes.contains(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static boolean replaceStockAnim(String fileName, InputStream source, Path target) throws IOException {
        Path staged = Files.createTempFile(target.getParent(), "anim-", ".tmp");
        try {
            Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);
            if (!isPreviousStockAnim(fileName, target)) {
                return false;
            }
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void check3DSkinFolder() {
        File skin3DFolder = PathConstants.getSkinRootDir();
        if (skin3DFolder.exists()) {
            return;
        }

        skin3DFolder.mkdir();
        String gameDir = PathConstants.getGameDirectory();
        File zipFile = new File(gameDir, PathConstants.RESOURCE_ZIP_NAME);

        boolean downloadSuccess = false;
        try {
            FileUtils.copyURLToFile(new URL(PathConstants.RESOURCE_DOWNLOAD_URL), zipFile, 30000, 30000);
            downloadSuccess = true;
        } catch (IOException e) {
            MmdSkinClient.logger.error("下载 3d-skin.zip 失败: {}", e.getMessage());
        }

        if (downloadSuccess) {
            try {
                unzip(zipFile.getAbsolutePath(), PathConstants.getSkinRootPath() + "/");
            } catch (IOException e) {
                MmdSkinClient.logger.error("解压 3d-skin.zip 失败: {}", e.getMessage());
            }
        }

        try {
            zipFile.delete();
        } catch (Exception ignored) {
        }
    }

    private static void unzip(String filename, String targetDir) throws IOException {
        ZipEntry entry;
        int entries = 0;
        long total = 0;
        try (FileInputStream fis = new FileInputStream(filename);
             ZipInputStream zis = new ZipInputStream(new BufferedInputStream(fis))) {
            while ((entry = zis.getNextEntry()) != null) {
                int count;
                byte[] data = new byte[BUFFER];
                String name = validateFilename(targetDir + entry.getName(), targetDir);
                File targetFile = new File(name);
                if (entry.isDirectory()) {
                    new File(name).mkdir();
                    continue;
                }
                if (!targetFile.getParentFile().exists()) {
                    targetFile.getParentFile().mkdirs();
                }
                try (FileOutputStream fos = new FileOutputStream(name);
                     BufferedOutputStream dest = new BufferedOutputStream(fos, BUFFER)) {
                    while (total + BUFFER <= TOO_BIG && (count = zis.read(data, 0, BUFFER)) != -1) {
                        dest.write(data, 0, count);
                        total += count;
                    }
                    dest.flush();
                }
                zis.closeEntry();
                entries++;
                if (entries > TOO_MANY) {
                    throw new IllegalStateException("解压文件数量过多");
                }
                if (total + BUFFER > TOO_BIG) {
                    throw new IllegalStateException("解压文件体积过大");
                }
            }
        }
    }

    private static String validateFilename(String filename, String intendedDir) throws IOException {
        File file = new File(filename);
        String canonicalPath = file.getCanonicalPath();
        String canonicalDir = new File(intendedDir).getCanonicalPath();
        if (canonicalPath.startsWith(canonicalDir)) {
            return canonicalPath;
        }
        throw new IllegalStateException("文件在目标解压目录之外");
    }
}
