// MutantBench programs/Day.java (main renamed to day, returns the day instead of printing it, other output removed; mutants are applied by import_mutantbench.py)

public class MBDayImpl
{

    // some mutants call abs, which MutantBench's program does not declare
    private static int abs(int x)
    {
        return x < 0 ? -x : x;
    }

    /*@ normal_behavior
      @ requires 1 <= day && day <= 31 && 1 <= month && month <= 12 && 1 <= year && year <= 65536;
      @ ensures month == 1 ==> \result == day;
      @ ensures month == 2 ==> \result == day + 31;
      @ ensures month == 3 ==> \result == day + 59 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 4 ==> \result == day + 90 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 5 ==> \result == day + 120 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 6 ==> \result == day + 151 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 7 ==> \result == day + 181 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 8 ==> \result == day + 212 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 9 ==> \result == day + 243 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 10 ==> \result == day + 273 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 11 ==> \result == day + 304 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @ ensures month == 12 ==> \result == day + 334 + ((year % 400 == 0 || (year % 4 == 0 && year % 100 != 0)) ? 1 : 0);
      @*/
    public static int day(int day, int month, int year)
{
	 int sum=0,leap;
	switch(month)
	{	case 1:sum=0;
			break;
		case 2:sum=31;
			break;
		case 3:sum=59;
			break;
		case 4:sum=90;
			break;
		case 5:sum=120;
			break;
		case 6:sum=151;
			break;
		case 7:sum=181;
			break;
		case 8:sum=212;
			break;
		case 9:sum=243;
			break;
		case 10:sum=273;
			break;
		case 11:sum=304;
			break;
		case 12:sum=334;
			break;
		default:
			break; }
	sum=sum+day;
	if(year%400==0||(year%4==0&&year%100!=0))
		leap=1;
	else
		leap=0;
	if(leap==1&&month>2)
		sum++;
	return sum;
}

}
