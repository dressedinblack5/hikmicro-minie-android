#include <stdio.h>
#include <stdlib.h>
#include <ctype.h>
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <errno.h>
#include <sys/ioctl.h>
#include <linux/uvcvideo.h>

#define UVC_GET_CUR 0x81
#define UVC_GET_MIN 0x82
#define UVC_GET_MAX 0x83
#define UVC_GET_RES 0x84
#define UVC_GET_LEN 0x85
#define UVC_GET_INFO 0x86
#define UVC_GET_DEF 0x87

static int xq(int fd,int unit,int sel,int q,unsigned char *buf,int size){
  struct uvc_xu_control_query x={.unit=unit,.selector=sel,.query=q,.size=size,.data=buf};
  return ioctl(fd,UVCIOC_CTRL_QUERY,&x);
}
static void dump(const char *tag, unsigned char *b, int len){
  printf("       %s [%d]:", tag, len);
  int lim = len < 64 ? len : 64;
  for(int i=0;i<lim;i++) printf(" %02x", b[i]);
  if(lim<len) printf(" ...");
  printf("\n       ascii: ");
  for(int i=0;i<lim;i++) putchar(isprint(b[i])?b[i]:'.');
  printf("\n");
}
int main(void){
  int fd=open("/dev/video0",O_RDWR);
  if(fd<0){perror("open");return 1;}
  int unit=10;
  for(int sel=1;sel<=10;sel++){
    unsigned char info=0, lenb[2]={0};
    if(xq(fd,unit,sel,UVC_GET_INFO,&info,1)<0){printf("sel %2d: INFO err %s\n",sel,strerror(errno));continue;}
    if(xq(fd,unit,sel,UVC_GET_LEN,lenb,2)<0){printf("sel %2d: INFO=0x%02x LEN err %s\n",sel,info,strerror(errno));continue;}
    int len=lenb[0]|(lenb[1]<<8);
    printf("sel %2d: INFO=0x%02x (get=%d set=%d auto=%d async=%d) LEN=%d\n",sel,info,
      !!(info&1),!!(info&2),!!(info&8),!!(info&16),len);
    if(len<1||len>4096){printf("       skip odd len\n");continue;}
    unsigned char *buf=calloc(1,len);
    if(xq(fd,unit,sel,UVC_GET_CUR,buf,len)==0) dump("CUR",buf,len);
    else printf("       CUR err %s\n",strerror(errno));
    if(xq(fd,unit,sel,UVC_GET_DEF,buf,len)==0) dump("DEF",buf,len);
    else printf("       DEF err %s\n",strerror(errno));
    free(buf);
  }
  close(fd);return 0;
}
