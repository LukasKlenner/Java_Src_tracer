// MutantBench programs/ArrayUtils.java (subarray(int[], int, int), method body verbatim; mutants are applied by import_mutantbench.py)

public class MBSubarrayImpl
{

    public static final int[] EMPTY_INT_ARRAY = new int[0];

    /*@ normal_behavior
      @ requires EMPTY_INT_ARRAY.length == 0;
      @ ensures array == null ==> \result == null;
      @ ensures array != null ==> \result != null;
      @ ensures array != null ==> \result.length == ((endIndexExclusive > array.length ? array.length : endIndexExclusive) > (startIndexInclusive < 0 ? 0 : startIndexInclusive) ? (endIndexExclusive > array.length ? array.length : endIndexExclusive) - (startIndexInclusive < 0 ? 0 : startIndexInclusive) : 0);
      @ ensures array != null ==> (\forall int i; 0 <= i && i < \result.length; \result[i] == array[(startIndexInclusive < 0 ? 0 : startIndexInclusive) + i]);
      @*/
    public static /*@ nullable @*/ int[] subarray(/*@ nullable @*/ int[] array, int startIndexInclusive, int endIndexExclusive)
    {
        if (array == null) {
            return null;
        }
        if (startIndexInclusive < 0) {
            startIndexInclusive = 0;
        }
        if (endIndexExclusive > array.length) {
            endIndexExclusive = array.length;
        }
        int newSize = endIndexExclusive - startIndexInclusive;
        if (newSize <= 0) {
            return EMPTY_INT_ARRAY;
        }

        int[] subarray = new int[newSize];
        System.arraycopy(array, startIndexInclusive, subarray, 0, newSize);
        return subarray;
    }

}
