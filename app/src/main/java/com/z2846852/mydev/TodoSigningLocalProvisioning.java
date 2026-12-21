package com.z2846852.mydev;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** The pending receipt stores only already-public/metadata fields; the signer stays in the vault. */
final class TodoSigningLocalProvisioning implements TodoSigningProvisioning.Local {
    private final TodoSigningVault vault;
    private final AtomicFile file;
    TodoSigningLocalProvisioning(Context context) {
        vault = new TodoSigningVault(context);
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "mytodo-signing-v2-receipt"));
    }

    @Override public String currentPin() throws Exception {
        try (TodoSigningBundle old = vault.load()) { return old == null ? null : old.fingerprint(); }
    }

    @Override public TodoSigningBundle loadOrCreate() throws Exception {
        return vault.loadOrCreate();
    }

    @Override public TodoSigningProvisioning.Receipt readReceipt() throws Exception {
        try (FileInputStream in = file.openRead()) {
            byte[] data = new byte[512];
            int length = 0;
            for (int count; length < data.length && (count = in.read(data, length, data.length - length)) != -1;) {
                length += count;
            }
            if (length == 0 || in.read() != -1) throw new IOException("Invalid local receipt");
            JSONObject object = new JSONObject(new String(data, 0, length, StandardCharsets.US_ASCII));
            if (object.length() != 3) throw new IOException("Invalid local receipt");
            return new TodoSigningProvisioning.Receipt(
                TodoSigningProvisioning.Binding.parse(object.getString("binding")),
                object.getString("created_at"), object.getString("updated_at"));
        } catch (FileNotFoundException gone) {
            if (file.getBaseFile().exists() || new File(file.getBaseFile().getPath() + ".bak").exists()) throw gone;
            return null;
        }
    }

    @Override public void writeReceipt(TodoSigningProvisioning.Receipt receipt) throws Exception {
        JSONObject object = new JSONObject().put("binding", receipt.binding().value())
            .put("created_at", receipt.createdAt()).put("updated_at", receipt.updatedAt());
        byte[] bytes = object.toString().getBytes(StandardCharsets.US_ASCII);
        FileOutputStream out = file.startWrite();
        try {
            out.write(bytes);
            file.finishWrite(out);
        } catch (Exception e) {
            file.failWrite(out);
            throw e;
        }
        if (!receipt.equals(readReceipt())) throw new IOException("Local receipt not confirmed");
    }
}
