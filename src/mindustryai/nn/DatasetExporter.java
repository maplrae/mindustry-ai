package mindustryai.nn;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯 Java 二进制训练样本格式（0.6.12）。
 *
 * 格式：magic "MNN2" + int version(2) + int featureCount + int headCount + int sampleCount，
 * 随后每条样本：float time + featureCount 个 float + headCount 个 int。
 * 不依赖 JSON/第三方库，跨平台大端字节序，可以直接给离线训练脚本读取。
 */
public final class DatasetExporter {

    private static final byte[] MAGIC = {'M', 'N', 'N', '2'};
    private static final int VERSION = 2;
    private static final int MAX_SAMPLES = 1_000_000;
    private static final int MAX_DIMENSION = 4096;

    private DatasetExporter() {
    }

    public static void write(Path path, List<DecisionSample> samples) throws IOException {
        try (OutputStream out = Files.newOutputStream(path)) {
            write(out, samples);
        }
    }

    public static void write(OutputStream out, List<DecisionSample> samples) throws IOException {
        if (samples == null) {
            throw new IllegalArgumentException("样本列表不能为空");
        }
        int featureCount = 0;
        int headCount = 0;
        if (!samples.isEmpty()) {
            featureCount = samples.get(0).featureCount();
            headCount = samples.get(0).headCount();
        }
        if (featureCount > MAX_DIMENSION || headCount > MAX_DIMENSION) {
            throw new IOException("样本维度超出上限");
        }

        DataOutputStream data = new DataOutputStream(out);
        data.write(MAGIC);
        data.writeInt(VERSION);
        data.writeInt(featureCount);
        data.writeInt(headCount);
        data.writeInt(samples.size());

        for (DecisionSample sample : samples) {
            if (sample.featureCount() != featureCount || sample.headCount() != headCount) {
                throw new IOException("样本维度不一致");
            }
            data.writeFloat(sample.time());
            for (float value : sample.features()) {
                data.writeFloat(value);
            }
            for (int label : sample.labels()) {
                data.writeInt(label);
            }
        }
        data.flush();
    }

    public static List<DecisionSample> read(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return read(in);
        }
    }

    public static List<DecisionSample> read(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        byte[] magic = new byte[MAGIC.length];
        try {
            data.readFully(magic);
        } catch (EOFException e) {
            throw new IOException("样本文件被截断（缺少文件头）", e);
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (magic[i] != MAGIC[i]) {
                throw new IOException("不是 MNN2 样本文件");
            }
        }
        int version = data.readInt();
        if (version != VERSION) {
            throw new IOException("不支持的样本版本：" + version);
        }
        int featureCount = data.readInt();
        int headCount = data.readInt();
        int sampleCount = data.readInt();
        if (featureCount < 0 || featureCount > MAX_DIMENSION
                || headCount < 0 || headCount > MAX_DIMENSION) {
            throw new IOException("样本维度非法：" + featureCount + "/" + headCount);
        }
        if (sampleCount < 0 || sampleCount > MAX_SAMPLES) {
            throw new IOException("样本数量非法：" + sampleCount);
        }

        List<DecisionSample> samples = new ArrayList<>(Math.min(sampleCount, 4096));
        for (int i = 0; i < sampleCount; i++) {
            float time = data.readFloat();
            float[] features = new float[featureCount];
            for (int f = 0; f < featureCount; f++) {
                features[f] = data.readFloat();
            }
            int[] labels = new int[headCount];
            for (int h = 0; h < headCount; h++) {
                labels[h] = data.readInt();
            }
            samples.add(new DecisionSample(features, labels, time));
        }
        return samples;
    }

    /** 内存编码，测试和离线导出共用。 */
    public static byte[] encode(List<DecisionSample> samples) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        write(buffer, samples);
        return buffer.toByteArray();
    }

    public static List<DecisionSample> decode(byte[] bytes) throws IOException {
        if (bytes == null) {
            throw new IllegalArgumentException("字节数组不能为空");
        }
        return read(new ByteArrayInputStream(bytes));
    }
}
