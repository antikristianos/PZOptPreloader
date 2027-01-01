package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;
import zombie.iso.IsoDirections;
import zombie.iso.IsoGridSquare;
import static net.bytebuddy.jar.asm.Opcodes.*;
import static zombie.iso.SpriteDetails.IsoFlagType.*;

/** Some open canopies consist of several adjacent map rooms named "empty". */
public final class OpenShelterRepair {
    private static final String SELF = "antikristianos/pzoptpreloader/OpenShelterRepair";
    private static final String CELL = "zombie/iso/fboRenderChunk/FBORenderCell";
    private static final String COVER = "pzopt/GroundCover";
    private static final String AO = "pzopt/ChunkAo";
    private static final String SQUARE = "zombie/iso/IsoGridSquare";
    private static final String TEST = "(L" + SQUARE + ";)Z";
    private static final String BLACK = "isBlackedOutBuildingSquare" + TEST;
    private static final String MATERIAL = "material(L" + SQUARE + ";)I";
    private static final String GATHER = "gather(Lzombie/iso/IsoChunk;)Lpzopt/GroundCover$ChunkInfo;";
    private static final String MASK = "exteriorMask([ILzombie/iso/IsoChunk;I)V";

    private OpenShelterRepair() {}

    private static boolean candidate(IsoGridSquare square) {
        if (!square.haveRoof || square.z < 0) return false;
        if (square.getRoomID() == -1L) return true;
        var room = square.getRoom();
        return room != null && room.def != null && "empty".equalsIgnoreCase(room.def.getName());
    }

    // Use loaded neighbours, including squares occupied by furniture. Movement links
    // can be null for chairs. Only the north or west owner of each edge carries flags.
    private static boolean open(IsoGridSquare square, IsoDirections dir) {
        for (int step = 0; step < 12; step++) {
            IsoGridSquare next = square.getAdjacentSquare(dir);
            if (next == null) return false;
            IsoGridSquare edge = dir == IsoDirections.N || dir == IsoDirections.W ? square : next;
            if (dir == IsoDirections.N || dir == IsoDirections.S) {
                if (edge.has(collideN) || edge.has(cutN) || edge.has(DoorWallN)
                        || edge.has(windowN) || edge.has(WindowN)) return false;
            // WallSE posts carry cutW for rendering. A real west collision still blocks this edge.
            } else if (edge.has(collideW) || (edge.has(cutW) && !edge.has(WallSE)) || edge.has(DoorWallW)
                    || edge.has(windowW) || edge.has(WindowW)) return false;
            if (!next.haveRoof) return next.getRoomID() == -1L && next.isOutside();
            if (!candidate(next)) return false;
            square = next;
        }
        return false;
    }

    private static boolean shelter(IsoGridSquare square) {
        if (square == null || !candidate(square)) return false;
        // Require three clear sides. One open doorway or a corridor cannot qualify.
        int sides = (open(square, IsoDirections.N) ? 1 : 0) + (open(square, IsoDirections.S) ? 1 : 0);
        if (sides == 0) return false;
        if (open(square, IsoDirections.W)) sides++;
        return sides == 3 || (sides == 2 && open(square, IsoDirections.E));
    }

    public static boolean blackout(boolean nativeBlack, IsoGridSquare square) {
        return nativeBlack && !shelter(square);
    }

    public static boolean groundExterior(IsoGridSquare square) {
        return square.isOutside() || shelter(square);
    }

    public static boolean shadowExterior(IsoGridSquare square) {
        return PhysicalShadowSources.exterior(square) || shelter(square);
    }

    static byte[] patch(String name, byte[] bytes) throws IOException {
        if (!CELL.equals(name) && !COVER.equals(name) && !AO.equals(name)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        var methods = Compatibility.methods(bytes);
        boolean known = switch (name) {
            case CELL -> "7aa8d250e05d7e406c1598b0b9c374751fec12ff314367c0e6f7d461663f2b53".equals(methods.get(BLACK));
            case COVER -> "23054c9e1635555043d98445ead765724252d115e05f155e40e23a1e569e3d64".equals(methods.get(MATERIAL))
                && "bfacd56cb2931de25710bb60e800c2ac78acdbbf320b409b0c60edd0197d9269".equals(methods.get(GATHER));
            // The existing roomless receiver correction must already be present.
            case AO -> "384740d6cc276c88c50a8feba663d7caf27e7c8b84fb4bae044282f4794779b3".equals(methods.get(MASK));
            default -> false;
        };
        if (!known || !name.equals(reader.getClassName())) throw new IOException("Unreviewed shelter input " + name);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] hits = {0};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override public MethodVisitor visitMethod(int a, String n, String d, String sig, String[] errors) {
                MethodVisitor out = super.visitMethod(a, n, d, sig, errors);
                String key = n + d;
                if (name.equals(CELL) && BLACK.equals(key)) return new MethodVisitor(ASM9, out) {
                    @Override public void visitInsn(int op) {
                        if (op == IRETURN) {
                            super.visitVarInsn(ALOAD, 1);
                            super.visitMethodInsn(INVOKESTATIC, SELF, "blackout", "(ZL" + SQUARE + ";)Z", false);
                            hits[0]++;
                        }
                        super.visitInsn(op);
                    }
                };
                boolean mask = name.equals(AO) && MASK.equals(key);
                if (!mask && !(name.equals(COVER) && (MATERIAL.equals(key) || GATHER.equals(key)))) return out;
                return new MethodVisitor(ASM9, out) {
                    @Override public void visitMethodInsn(int op, String owner, String call, String desc, boolean itf) {
                        if (mask ? op == INVOKESTATIC && owner.equals("antikristianos/pzoptpreloader/PhysicalShadowSources")
                                && call.equals("exterior") && desc.equals(TEST)
                                : op == INVOKEVIRTUAL && owner.equals(SQUARE) && call.equals("isOutside") && desc.equals("()Z")) {
                            super.visitMethodInsn(INVOKESTATIC, SELF, mask ? "shadowExterior" : "groundExterior", TEST, false);
                            hits[0]++;
                        } else super.visitMethodInsn(op, owner, call, desc, itf);
                    }
                };
            }
        }, 0);
        if (hits[0] != (name.equals(CELL) ? 6 : name.equals(COVER) ? 2 : 1))
            throw new IOException("Unexpected shelter sites in " + name);
        return writer.toByteArray();
    }
}
