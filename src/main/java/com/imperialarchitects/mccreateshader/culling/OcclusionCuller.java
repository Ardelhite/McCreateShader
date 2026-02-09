package com.imperialarchitects.mccreateshader.culling;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.*;

/**
 * Graph-based occlusion culling inspired by Sodium's approach.
 * Traverses the chunk section graph from the camera position using BFS,
 * skipping sections that are fully occluded by opaque geometry.
 *
 * Each section tracks face-to-face visibility (which faces can "see" which other faces).
 * If a section is fully opaque on all faces, it blocks visibility through it.
 *
 * Full integration with the rendering pipeline happens in Phase 5.
 * This class implements the core algorithm.
 */
public final class OcclusionCuller {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 6 faces of a section: -X, +X, -Y, +Y, -Z, +Z */
    public static final int FACE_NEG_X = 0, FACE_POS_X = 1;
    public static final int FACE_NEG_Y = 2, FACE_POS_Y = 3;
    public static final int FACE_NEG_Z = 4, FACE_POS_Z = 5;
    public static final int FACE_COUNT = 6;

    /**
     * Visibility data for a single chunk section (16x16x16).
     * Stores which incoming face can see which outgoing faces.
     */
    public static class SectionVisibility {
        // Bitmask: visibilityMatrix[inFace] has bits set for each outFace that is visible
        private final int[] visibilityMatrix = new int[FACE_COUNT];
        private boolean fullyOpaque = false;

        /**
         * Mark that incoming face can see outgoing face.
         */
        public void setVisible(int inFace, int outFace) {
            visibilityMatrix[inFace] |= (1 << outFace);
        }

        /**
         * Check if incoming face can see outgoing face.
         */
        public boolean canSee(int inFace, int outFace) {
            return (visibilityMatrix[inFace] & (1 << outFace)) != 0;
        }

        /**
         * Get all visible outgoing faces for a given incoming face as a bitmask.
         */
        public int getVisibleFaces(int inFace) {
            return visibilityMatrix[inFace];
        }

        /**
         * Mark section as fully opaque (blocks all visibility).
         */
        public void setFullyOpaque(boolean opaque) {
            this.fullyOpaque = opaque;
            if (opaque) {
                Arrays.fill(visibilityMatrix, 0);
            }
        }

        /**
         * Mark section as fully transparent (all faces see all faces).
         */
        public void setFullyTransparent() {
            this.fullyOpaque = false;
            int allFaces = (1 << FACE_COUNT) - 1;
            Arrays.fill(visibilityMatrix, allFaces);
        }

        public boolean isFullyOpaque() {
            return fullyOpaque;
        }
    }

    /**
     * Result of occlusion culling: set of visible section coordinates.
     */
    public static class CullResult {
        private final Set<Long> visibleSections = new HashSet<>();

        public void addVisible(int x, int y, int z) {
            visibleSections.add(packCoord(x, y, z));
        }

        public boolean isVisible(int x, int y, int z) {
            return visibleSections.contains(packCoord(x, y, z));
        }

        public int getVisibleCount() {
            return visibleSections.size();
        }

        private static long packCoord(int x, int y, int z) {
            return ((long) x & 0x3FFFFF) << 42 | ((long) y & 0xFFFFF) << 22 | ((long) z & 0x3FFFFF);
        }
    }

    /**
     * Perform BFS-based occlusion culling from the camera section.
     *
     * @param camSectionX camera section X coordinate
     * @param camSectionY camera section Y coordinate
     * @param camSectionZ camera section Z coordinate
     * @param renderDistance render distance in sections
     * @param visibilityProvider provides SectionVisibility for each section coordinate
     * @return the set of visible sections
     */
    public CullResult computeVisibleSections(
            int camSectionX, int camSectionY, int camSectionZ,
            int renderDistance,
            SectionVisibilityProvider visibilityProvider
    ) {
        CullResult result = new CullResult();

        // BFS queue: (sectionX, sectionY, sectionZ, incomingFaceMask)
        Queue<long[]> queue = new ArrayDeque<>();

        // Start from camera section - all faces are "incoming" (can see all directions)
        int allFaces = (1 << FACE_COUNT) - 1;
        queue.add(new long[]{camSectionX, camSectionY, camSectionZ, allFaces});
        result.addVisible(camSectionX, camSectionY, camSectionZ);

        // Direction offsets: -X, +X, -Y, +Y, -Z, +Z
        int[][] offsets = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};
        // Opposite face indices
        int[] oppositeFace = {FACE_POS_X, FACE_NEG_X, FACE_POS_Y, FACE_NEG_Y, FACE_POS_Z, FACE_NEG_Z};

        while (!queue.isEmpty()) {
            long[] current = queue.poll();
            int cx = (int) current[0], cy = (int) current[1], cz = (int) current[2];
            int inFaceMask = (int) current[3];

            SectionVisibility visibility = visibilityProvider.getVisibility(cx, cy, cz);
            if (visibility == null || visibility.isFullyOpaque()) {
                continue;
            }

            // Compute which outgoing faces are visible from the incoming faces
            int outFaceMask = 0;
            for (int inFace = 0; inFace < FACE_COUNT; inFace++) {
                if ((inFaceMask & (1 << inFace)) != 0) {
                    outFaceMask |= visibility.getVisibleFaces(inFace);
                }
            }

            // Traverse to neighbor sections through visible outgoing faces
            for (int outFace = 0; outFace < FACE_COUNT; outFace++) {
                if ((outFaceMask & (1 << outFace)) == 0) continue;

                int nx = cx + offsets[outFace][0];
                int ny = cy + offsets[outFace][1];
                int nz = cz + offsets[outFace][2];

                // Check render distance bounds
                if (Math.abs(nx - camSectionX) > renderDistance
                        || Math.abs(ny - camSectionY) > renderDistance
                        || Math.abs(nz - camSectionZ) > renderDistance) {
                    continue;
                }

                if (!result.isVisible(nx, ny, nz)) {
                    result.addVisible(nx, ny, nz);
                    // The incoming face for the neighbor is the opposite of our outgoing face
                    queue.add(new long[]{nx, ny, nz, 1 << oppositeFace[outFace]});
                }
            }
        }

        return result;
    }

    /**
     * Provider interface for section visibility data.
     */
    @FunctionalInterface
    public interface SectionVisibilityProvider {
        SectionVisibility getVisibility(int sectionX, int sectionY, int sectionZ);
    }
}
