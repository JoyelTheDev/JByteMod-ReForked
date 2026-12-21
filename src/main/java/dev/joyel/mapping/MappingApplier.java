package dev.joyel.mapping;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.Map;

public final class MappingApplier {

    private MappingApplier() {}

    public static Map<String, ClassNode> apply(Map<String, ClassNode> classes, MappingSet mappings) {
        JbmRemapper remapper = new JbmRemapper(mappings);
        Map<String, ClassNode> result = new LinkedHashMap<String, ClassNode>();
        for (ClassNode original : classes.values()) {
            try {
                ClassWriter writer = new ClassWriter(0);
                original.accept(new ClassRemapper(writer, remapper));
                ClassNode node = new ClassNode();
                new ClassReader(writer.toByteArray()).accept(node, 0);
                if (result.putIfAbsent(node.name, node) != null) {
                    throw new IllegalArgumentException("Duplicate class " + node.name);
                }
                Set<String> fields = new HashSet<>();
                for (var f : node.fields) {
                    if (!fields.add(f.name + "\0" + f.desc))
                        throw new IllegalArgumentException("Duplicate field " + f.name + " " + f.desc);
                }
                Set<String> methods = new HashSet<>();
                for (var method : node.methods) {
                    if (!methods.add(method.name + "\0" + method.desc))
                        throw new IllegalArgumentException("Duplicate method " + method.name + method.desc);
                }
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("Mapping failed for " + original.name + ": " + ex.getMessage(), ex);
            }
        }
        return result;
    }

    private static final class JbmRemapper extends Remapper {
        private final MappingSet mappings;

        JbmRemapper(MappingSet mappings) {
            this.mappings = mappings;
        }

        @Override
        public String map(String internalName) {
            String mapped = mappings.getClass(internalName);
            return mapped != null ? mapped : internalName;
        }

        @Override
        public String mapFieldName(String owner, String name, String descriptor) {
            String mapped = mappings.getField(owner, name, descriptor);
            if (mapped == null) mapped = mappings.getField(owner, name, "");
            return mapped != null ? mapped : name;
        }

        @Override
        public String mapMethodName(String owner, String name, String descriptor) {
            String mapped = mappings.getMethod(owner, name, descriptor);
            return mapped != null ? mapped : name;
        }
    }
}
