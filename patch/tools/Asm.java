import brut.androlib.smali.SmaliBuilder;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.writer.builder.DexBuilder;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class Asm {
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        File out = new File(args[1]);
        int api = args.length > 2 ? Integer.parseInt(args[2]) : 26;
        List<File> files = new ArrayList<>();
        collect(dir, files);
        System.out.println("smali files: " + files.size());
        SmaliBuilder builder = new SmaliBuilder(api);
        DexBuilder dex = new DexBuilder(new Opcodes(api));
        int ok = 0;
        for (File f : files) {
            if (builder.buildFile(f, dex)) {
                ok++;
            } else {
                System.err.println("failed: " + f);
            }
        }
        System.out.println("assembled: " + ok);
        dex.writeTo(new FileDataStore(out));
        System.out.println("written " + out.length() + " bytes");
    }

    private static void collect(File dir, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, out);
            } else if (f.getName().endsWith(".smali")) {
                out.add(f);
            }
        }
    }
}
